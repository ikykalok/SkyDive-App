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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ikykalok.skydive.BuildConfig
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.config.ExecutionMode
import com.ikykalok.skydive.core.config.SkyDiveLanguages
import com.ikykalok.skydive.core.config.SttEngine
import com.ikykalok.skydive.core.config.VoiceMacro
import com.ikykalok.skydive.core.providers.ApiAutoDetector
import com.ikykalok.skydive.core.providers.DetectionResult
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
 * Cleanly categorized 7-section Settings (exact DESIGN.md mental model):
 * 1. API & Models
 * 2. Modes & Agent Behavior
 * 3. Voice & Language
 * 4. Top HUD & Experience
 * 5. Safety & Privacy
 * 6. Permissions & Diagnostics
 * 7. Activity & Run Log
 */
@Composable
fun SettingsScreen(
    app: SkyDiveApplication,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by app.agentController.settings.collectAsState()

    var apiKeyInput by remember { mutableStateOf("") }
    var baseUrlInput by remember { mutableStateOf(settings.baseUrl) }
    var plannerInput by remember { mutableStateOf(settings.plannerSpec) }
    var deciderInput by remember { mutableStateOf(settings.deciderSpec) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<DetectionResult?>(null) }
    var doctorResults by remember { mutableStateOf<List<DoctorCheck>>(emptyList()) }
    var historyEntries by remember { mutableStateOf(app.historyStore.list()) }
    val updateState by app.appUpdater.state.collectAsState()
    var newMacroPhrase by remember { mutableStateOf("") }
    var newMacroInstruction by remember { mutableStateOf("") }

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

        // 1. API & Models
        StationeryCard {
            Text("1. API & Models", style = MaterialTheme.typography.titleMedium)
            Text(
                "Active: ${settings.providerId} • Planner: ${settings.plannerSpec} • Fast Decider: ${settings.deciderSpec}",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = { Text("Paste API Key (auto-detects provider)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CapsuleGhostButton("FreeLLMAPI", onClick = {
                    baseUrlInput = "http://127.0.0.1:31415/v1"
                    plannerInput = "freellmapi:auto:smart"
                    deciderInput = "freellmapi:auto:fast"
                })
                CapsuleGhostButton("Ollama", onClick = {
                    baseUrlInput = "http://127.0.0.1:11434/v1"
                    plannerInput = "ollama:qwen2.5vl:7b"
                    deciderInput = "local"
                })
                CapsuleGhostButton("LM Studio", onClick = {
                    baseUrlInput = "http://127.0.0.1:1234/v1"
                })
            }
            OutlinedTextField(
                value = baseUrlInput,
                onValueChange = { baseUrlInput = it },
                label = { Text("Base URL (e.g. http://192.168.1.x:31415/v1)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = plannerInput,
                onValueChange = { plannerInput = it },
                label = { Text("Planner Model Spec") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = deciderInput,
                onValueChange = { deciderInput = it },
                label = { Text("Fast Decision Model Spec") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CapsulePrimaryButton(
                    text = if (testing) "Testing…" else "Test & Save",
                    enabled = !testing,
                    onClick = {
                        testing = true
                        scope.launch {
                            val res = ApiAutoDetector.detectAndTest(
                                app.agentController.llmClient.httpClient,
                                apiKeyInput,
                                baseUrlInput
                            )
                            testResult = res
                            testing = false
                            if (res.ok) {
                                if (apiKeyInput.isNotBlank()) app.keyStore.saveApiKey(res.providerId, apiKeyInput)
                                plannerInput = res.plannerSpec
                                deciderInput = res.deciderSpec
                                app.agentController.updateSettings {
                                    it.copy(
                                        providerId = res.providerId,
                                        baseUrl = res.baseUrl,
                                        plannerSpec = res.plannerSpec,
                                        deciderSpec = res.deciderSpec
                                    )
                                }
                            }
                        }
                    }
                )
                CapsuleGhostButton("Save Manual", onClick = {
                    val vendor = plannerInput.substringBefore(':').ifBlank { settings.providerId }
                    if (apiKeyInput.isNotBlank()) app.keyStore.saveApiKey(vendor, apiKeyInput)
                    app.agentController.updateSettings {
                        it.copy(
                            providerId = vendor,
                            baseUrl = baseUrlInput.trim(),
                            plannerSpec = plannerInput.trim(),
                            deciderSpec = deciderInput.trim()
                        )
                    }
                })
            }
            testResult?.let { res ->
                Text(
                    text = res.summaryBadge(),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (res.ok) SkyDiveColors.AccentTeal else SkyDiveColors.ErrorCrimson
                )
            }
        }

        // 2. Modes & Agent Behavior
        StationeryCard {
            Text("2. Modes & Agent Behavior", style = MaterialTheme.typography.titleMedium)
            SettingSwitchRow(
                title = "Allow Drive Mode (real touch gestures)",
                subtitle = "Touching the screen stops active gestures immediately.",
                checked = settings.driveAllowed
            ) { checked -> app.agentController.updateSettings { it.copy(driveAllowed = checked) } }
            SettingSwitchRow(
                title = "Instant Commands (no LLM)",
                subtitle = "Scroll, back, home, open apps, and repeats run in ~10–25ms.",
                checked = settings.instantCommandsEnabled
            ) { checked -> app.agentController.updateSettings { it.copy(instantCommandsEnabled = checked) } }
            SettingSwitchRow(
                title = "Streaming Action Dispatch",
                subtitle = "Runs each command line the instant it completes streaming.",
                checked = settings.streamingDispatch
            ) { checked -> app.agentController.updateSettings { it.copy(streamingDispatch = checked) } }
            SettingSwitchRow(
                title = "Remote Brain Mode (Advanced)",
                subtitle = "Connect to a desktop freefall serve WebSocket instead of running standalone.",
                checked = settings.remoteBrainEnabled
            ) { checked -> app.agentController.updateSettings { it.copy(remoteBrainEnabled = checked) } }
            if (settings.remoteBrainEnabled) {
                OutlinedTextField(
                    value = settings.remoteBrainUrl,
                    onValueChange = { url -> app.agentController.updateSettings { it.copy(remoteBrainUrl = url) } },
                    label = { Text("Remote Brain WebSocket URL (ws:// or wss://)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Text("Default mode: ${settings.defaultMode.title}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ExecutionMode.entries.forEach { m ->
                    CapsuleGhostButton(m.title, onClick = { app.agentController.setMode(m) })
                }
            }
        }

        // 3. Voice & Language
        StationeryCard {
            Text("3. Voice & Language", style = MaterialTheme.typography.titleMedium)
            SettingSwitchRow(
                title = "Live Full-Duplex Voice Mode",
                subtitle = "Opt-in realtime streaming voice + screen session.",
                checked = settings.liveVoiceMode
            ) { checked -> app.agentController.updateSettings { it.copy(liveVoiceMode = checked) } }
            SettingSwitchRow(
                title = "Spoken Replies (off by default)",
                subtitle = "Reads text responses aloud using Android TTS.",
                checked = settings.spokenReplies
            ) { checked -> app.agentController.updateSettings { it.copy(spokenReplies = checked) } }
            SettingSwitchRow(
                title = "Volume Down x2 Kill Switch",
                subtitle = "Double-press Volume Down within 1s to stop instantly.",
                checked = settings.volumeKillSwitchEnabled
            ) { checked -> app.agentController.updateSettings { it.copy(volumeKillSwitchEnabled = checked) } }
            Text("Speech-to-Text: ${settings.sttEngine.label}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(SttEngine.ON_DEVICE, SttEngine.GROQ, SttEngine.OPENAI).forEach { e ->
                    CapsuleGhostButton(e.label.substringBefore(" "), onClick = {
                        app.agentController.updateSettings { it.copy(sttEngine = e) }
                    })
                }
            }
            Text(
                "Language: ${SkyDiveLanguages.all.firstOrNull { it.code == settings.sttLanguage }?.label ?: settings.sttLanguage}",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("auto", "en", "hi", "hi-Latn", "es").forEach { code ->
                    CapsuleGhostButton(code, onClick = {
                        app.agentController.updateSettings { it.copy(sttLanguage = code) }
                    })
                }
            }
        }

        // 4. Top HUD & Experience
        StationeryCard {
            Text("4. Top HUD & Experience", style = MaterialTheme.typography.titleMedium)
            SettingSwitchRow(
                title = "Top Floating Response Pill",
                subtitle = "Shows listening waveforms, streaming answers, and Stop over any app.",
                checked = settings.topHudEnabled
            ) { checked -> app.agentController.updateSettings { it.copy(topHudEnabled = checked) } }
            SettingSwitchRow(
                title = "Show Elapsed Timer",
                subtitle = "Displays M:SS timer during active runs.",
                checked = settings.showElapsedTimer
            ) { checked -> app.agentController.updateSettings { it.copy(showElapsedTimer = checked) } }
            SettingSwitchRow(
                title = "Tactile Sound Cues",
                subtitle = "Optional subtle stationery clicks and chimes.",
                checked = settings.soundCuesEnabled
            ) { checked -> app.agentController.updateSettings { it.copy(soundCuesEnabled = checked) } }
            Slider(
                value = settings.soundVolume,
                onValueChange = { v -> app.agentController.updateSettings { it.copy(soundVolume = v) } },
                colors = SliderDefaults.colors(thumbColor = SkyDiveColors.AccentTeal, activeTrackColor = SkyDiveColors.AccentTeal)
            )
            SettingSwitchRow(
                title = "Reduced Motion",
                subtitle = "Uses gentle fades instead of spring motion.",
                checked = settings.reducedMotion
            ) { checked -> app.agentController.updateSettings { it.copy(reducedMotion = checked) } }
        }

        // 5. Safety & Privacy
        StationeryCard {
            Text("5. Safety & Privacy", style = MaterialTheme.typography.titleMedium)
            Text(
                "Logins, passwords, OTPs, signatures, and payments ALWAYS ask for confirmation — even if optional prompts below are turned off.",
                fontSize = 12.sp,
                color = SkyDiveColors.AccentTeal,
                fontWeight = FontWeight.Medium
            )
            SettingSwitchRow(
                title = "Ask before sending messages/emails",
                checked = settings.confirmSend
            ) { checked -> app.agentController.updateSettings { it.copy(confirmSend = checked) } }
            SettingSwitchRow(
                title = "Ask before deleting items",
                checked = settings.confirmDelete
            ) { checked -> app.agentController.updateSettings { it.copy(confirmDelete = checked) } }
            SettingSwitchRow(
                title = "Ask before uninstall / force-stop",
                checked = settings.confirmCloseOrUninstall
            ) { checked -> app.agentController.updateSettings { it.copy(confirmCloseOrUninstall = checked) } }
            SettingSwitchRow(
                title = "Hide passwords & password managers",
                subtitle = "Blacks out password fields, 1Password, Bitwarden, KeePassDX, Proton Pass, Dashlane, LastPass, and Google Password Manager.",
                checked = settings.hidePasswordsAndManagers
            ) { checked -> app.agentController.updateSettings { it.copy(hidePasswordsAndManagers = checked) } }
            SettingSwitchRow(
                title = "Private Mode (Single-App Isolation)",
                subtitle = "Black out frames and block control outside one chosen app.",
                checked = settings.privateModeEnabled
            ) { checked -> app.agentController.updateSettings { it.copy(privateModeEnabled = checked) } }
            if (settings.privateModeEnabled) {
                OutlinedTextField(
                    value = settings.privateAppPackage,
                    onValueChange = { pkg -> app.agentController.updateSettings { it.copy(privateAppPackage = pkg.trim()) } },
                    label = { Text("Allowed app package (e.g. com.android.chrome)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // 6. Permissions & Diagnostics
        StationeryCard {
            Text("6. Permissions & Diagnostics", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CapsuleGhostButton("Accessibility", onClick = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                })
                CapsuleGhostButton("Overlay", onClick = {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                })
                CapsulePrimaryButton("Run Doctor", onClick = {
                    doctorResults = SkyDiveDoctor.run(context, settings, app.keyStore)
                })
            }
            doctorResults.forEach { check ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    StatusPill(label = check.name, ok = check.ok)
                    Text(check.detail, fontSize = 11.5.sp, color = SkyDiveColors.CardSoftInk)
                }
            }
        }

        // 7. Activity & Run Log (strictly redacted)
        StationeryCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("7. Activity & Run Log", style = MaterialTheme.typography.titleMedium)
                CapsuleGhostButton("Clear", onClick = {
                    app.historyStore.clear()
                    historyEntries = emptyList()
                })
            }
            if (historyEntries.isEmpty()) {
                Text("No runs yet. Try a voice or text command to populate history.", style = MaterialTheme.typography.bodySmall)
            } else {
                historyEntries.take(15).forEach { entry ->
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text("${entry.prompt} (${entry.mode})", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = SkyDiveColors.Ink)
                        Text(
                            "${entry.status} • obs ${entry.clocks.observationMs}ms • inf ${entry.clocks.inferenceMs}ms • act ${entry.clocks.dispatchMs}ms",
                            fontSize = 11.sp,
                            color = SkyDiveColors.SoftInk
                        )
                    }
                }
            }
        }

        // 8. Voice Macros & Custom Routines
        StationeryCard {
            Text("8. Voice Macros & Routines", style = MaterialTheme.typography.titleMedium)
            settings.voiceMacros.forEach { macro ->
                Text("• \"${macro.phrase}\" → ${macro.instruction}", fontSize = 12.sp, color = SkyDiveColors.Ink)
            }
            OutlinedTextField(
                value = newMacroPhrase,
                onValueChange = { newMacroPhrase = it },
                label = { Text("Trigger phrase (e.g. clean up)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = newMacroInstruction,
                onValueChange = { newMacroInstruction = it },
                label = { Text("Action instruction") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            CapsuleGhostButton("Add Macro", onClick = {
                if (newMacroPhrase.isNotBlank() && newMacroInstruction.isNotBlank()) {
                    val m = VoiceMacro(newMacroPhrase.trim(), newMacroInstruction.trim())
                    app.agentController.updateSettings { it.copy(voiceMacros = it.voiceMacros + m) }
                    newMacroPhrase = ""
                    newMacroInstruction = ""
                }
            })
        }

        // 9. Updates & About (Seamless No-Uninstall Updates)
        StationeryCard {
            Text("9. Updates & About", style = MaterialTheme.typography.titleMedium)
            Text(
                "SkyDive v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) • ${BuildConfig.APPLICATION_ID}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Updates are signed with the same permanent keystore so they install cleanly on top of your existing app — no uninstall required.",
                fontSize = 11.5.sp,
                color = SkyDiveColors.SoftInk
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CapsulePrimaryButton("Check for Updates", onClick = {
                    scope.launch { app.appUpdater.checkForUpdates() }
                })
                if (updateState is UpdateState.Available) {
                    val rel = (updateState as UpdateState.Available).release
                    CapsuleGhostButton("Install ${rel.tag}", onClick = {
                        scope.launch { app.appUpdater.downloadAndInstall(rel) }
                    })
                }
            }
            when (val st = updateState) {
                is UpdateState.Checking -> Text("Checking GitHub Releases…", fontSize = 12.sp, color = SkyDiveColors.SoftInk)
                is UpdateState.UpToDate -> Text("You are on the latest version (v${st.currentVersion}).", fontSize = 12.sp, color = SkyDiveColors.AccentTeal)
                is UpdateState.Available -> Text("New release found: ${st.release.title}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.AccentTeal)
                is UpdateState.Error -> Text(st.message, fontSize = 12.sp, color = SkyDiveColors.ErrorCrimson)
                else -> {}
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SkyDiveColors.Ink)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = SkyDiveColors.White,
                checkedTrackColor = SkyDiveColors.AccentTeal
            )
        )
    }
}
