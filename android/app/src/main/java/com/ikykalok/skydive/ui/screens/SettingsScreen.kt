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
import com.ikykalok.skydive.core.config.AppPrivacyRule
import com.ikykalok.skydive.core.config.ApprovalTier
import com.ikykalok.skydive.core.config.CapsuleSize
import com.ikykalok.skydive.core.config.ControlPacing
import com.ikykalok.skydive.core.config.CustomProviderConfig
import com.ikykalok.skydive.core.config.ExecutionMode
import com.ikykalok.skydive.core.config.SpeedProfile
import com.ikykalok.skydive.core.config.SttMode
import com.ikykalok.skydive.core.config.VerificationMode
import com.ikykalok.skydive.core.config.VoiceEngineMode
import com.ikykalok.skydive.core.config.VoiceMacro
import com.ikykalok.skydive.core.providers.ApiAutoDetector
import com.ikykalok.skydive.core.providers.DetectionResult
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.core.storage.JsonlTraceLogger
import com.ikykalok.skydive.core.update.UpdateState
import com.ikykalok.skydive.platform.doctor.DoctorCheck
import com.ikykalok.skydive.platform.doctor.SkyDiveDoctor
import com.ikykalok.skydive.ui.components.CapsuleGhostButton
import com.ikykalok.skydive.ui.components.CapsulePrimaryButton
import com.ikykalok.skydive.ui.components.StationeryCard
import com.ikykalok.skydive.ui.components.StatusPill
import com.ikykalok.skydive.ui.theme.SkyDiveColors
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Organized 7-Category Settings Screen (SkyDive v1.0.2 — DESIGN.md Warm Light Theme):
 * 1. API Connection (1-Box Universal Connect + Dedicated Custom AI Provider Manager)
 * 2. Pointer, HUD & Verification (Skywing, Grid, Single/Dual, Check Each Step, ML Kit OCR)
 * 3. Voice & Language (Multi-engine STT, Wide Endpointing, Spoken Replies, 15+ Languages)
 * 4. Safety, Approval Tiers & Per-App Privacy Rules (Allow / Observe Only / Exclude + App Memory)
 * 5. Workflows & Voice Macros
 * 6. Diagnostics, readiness.json, JSONL Run Traces & Crash Log Viewer
 * 7. Key-Free Backup & Seamless Zero-Uninstall Updates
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
    val brainVerify by app.agentController.brainVerify.collectAsState()

    var apiKeyInput by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<DetectionResult?>(null) }

    // Custom AI Provider CRUD state
    var showCustomDrawer by remember { mutableStateOf(false) }
    var customName by remember { mutableStateOf("FreeLLMAPI") }
    var customUrl by remember { mutableStateOf("http://127.0.0.1:31415/v1") }
    var customKey by remember { mutableStateOf("") }
    var customProtocol by remember { mutableStateOf("openai") }
    var customStatus by remember { mutableStateOf("") }

    // Privacy & App Memory state
    var rulePkg by remember { mutableStateOf("") }
    var ruleMode by remember { mutableStateOf(AppPrivacyRule.EXCLUDE) }
    var notePkg by remember { mutableStateOf("") }
    var noteBody by remember { mutableStateOf("") }

    // Macros & Diagnostics state
    var doctorResults by remember { mutableStateOf<List<DoctorCheck>>(emptyList()) }
    var readinessText by remember { mutableStateOf("") }
    var tracePreview by remember { mutableStateOf("") }
    var crashText by remember { mutableStateOf(CrashLogger.readLast(context)) }
    var backupStatus by remember { mutableStateOf("") }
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

        // 1. API Connection + Custom AI Provider CRUD Manager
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
                enabled = !connecting && apiKeyInput.isNotBlank(),
                onClick = {
                    connecting = true
                    scope.launch {
                        val res = ApiAutoDetector.detectAndTest(app.agentController.llmClient.httpClient, apiKeyInput)
                        testResult = res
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
            testResult?.let { res ->
                Text(res.summaryBadge(), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (res.ok) SkyDiveColors.AccentTeal else SkyDiveColors.ErrorCrimson)
            }

            // Saved Custom Providers quick switcher
            if (settings.customProviders.isNotEmpty()) {
                Text("Saved Custom Providers:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.Ink)
                settings.customProviders.forEach { cp ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("${cp.name} • ${cp.defaultModel} (${cp.lastLatencyMs}ms)", fontSize = 11.5.sp, color = SkyDiveColors.SoftInk, modifier = Modifier.weight(1f))
                        CapsuleGhostButton("Use", onClick = {
                            app.agentController.updateSettings {
                                it.copy(
                                    apiConnected = true,
                                    providerId = if (cp.protocol == "anthropic") "anthropic-compatible" else if (cp.baseUrl.contains("31415")) "freellmapi" else "openai-compatible",
                                    providerDisplayName = cp.name,
                                    baseUrl = cp.baseUrl,
                                    modelId = cp.defaultModel,
                                    plannerSpec = "${if (cp.baseUrl.contains("31415")) "freellmapi" else "openai-compatible"}:${cp.defaultModel}",
                                    lastLatencyMs = cp.lastLatencyMs,
                                    availableModels = cp.availableModels,
                                    activeCustomProviderId = cp.id
                                )
                            }
                        })
                    }
                }
            }

            TextButton(onClick = { showCustomDrawer = !showCustomDrawer }) {
                Text(if (showCustomDrawer) "Hide Custom AI Provider" else "Custom AI Provider (FreeLLMAPI / Ollama / OpenAI / Anthropic Compatible)")
            }
            if (showCustomDrawer) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CapsuleGhostButton("FreeLLMAPI", onClick = { customName = "FreeLLMAPI"; customUrl = "http://127.0.0.1:31415/v1"; customProtocol = "openai" })
                    CapsuleGhostButton("Ollama", onClick = { customName = "Ollama"; customUrl = "http://127.0.0.1:11434/v1"; customProtocol = "openai" })
                    CapsuleGhostButton("LM Studio", onClick = { customName = "LM Studio"; customUrl = "http://127.0.0.1:1234/v1"; customProtocol = "openai" })
                }
                OutlinedTextField(value = customName, onValueChange = { customName = it }, label = { Text("Provider Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = customUrl, onValueChange = { customUrl = it }, label = { Text("Base URL (HTTP local/LAN or HTTPS)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = customKey, onValueChange = { customKey = it }, label = { Text("API Key (optional; short keys like 'api' work)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CapsuleGhostButton(if (customProtocol == "openai") "OpenAI Format ✓" else "OpenAI Format", onClick = { customProtocol = "openai" })
                    CapsuleGhostButton(if (customProtocol == "anthropic") "Anthropic Format ✓" else "Anthropic Format", onClick = { customProtocol = "anthropic" })
                }
                CapsulePrimaryButton("Fetch Models & Save Provider", onClick = {
                    scope.launch {
                        customStatus = "Probing $customUrl…"
                        val res = ApiAutoDetector.detectAndTest(app.agentController.llmClient.httpClient, customKey, customUrl)
                        if (res.ok) {
                            val id = UUID.randomUUID().toString().take(8)
                            if (customKey.isNotBlank()) app.keyStore.saveApiKey("custom_$id", customKey.trim())
                            val entry = CustomProviderConfig(
                                id = id,
                                name = customName.trim().ifBlank { res.displayName },
                                baseUrl = res.baseUrl,
                                protocol = customProtocol,
                                defaultModel = res.modelId,
                                availableModels = res.availableModels,
                                lastLatencyMs = res.latencyMs
                            )
                            app.agentController.updateSettings {
                                it.copy(
                                    customProviders = it.customProviders + entry,
                                    activeCustomProviderId = id,
                                    apiConnected = true,
                                    providerId = res.providerId,
                                    providerDisplayName = entry.name,
                                    baseUrl = entry.baseUrl,
                                    modelId = entry.defaultModel,
                                    plannerSpec = res.plannerSpec,
                                    modelSupportsVision = res.supportsVision,
                                    lastLatencyMs = res.latencyMs,
                                    availableModels = res.availableModels
                                )
                            }
                            customStatus = "✓ Saved & connected: ${entry.name} (${res.modelId}, ${res.latencyMs}ms)"
                            customKey = ""
                        } else {
                            customStatus = "✗ ${res.error}"
                        }
                    }
                }, modifier = Modifier.fillMaxWidth())
                if (customStatus.isNotBlank()) Text(customStatus, fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
            }
        }

        // 2. Modes, Pointer Arrow & Speed
        StationeryCard {
            Text("2. Execution Speed & Navigation Arrow", style = MaterialTheme.typography.titleMedium)
            Text("Speed Profile: ${settings.speedProfile.label}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SpeedProfile.entries.forEach { sp ->
                    CapsuleGhostButton(
                        if (settings.speedProfile == sp) "${sp.label} ✓" else sp.label,
                        onClick = {
                            app.agentController.updateSettings {
                                it.copy(speedProfile = sp, arrowGlideMs = sp.glideMs)
                            }
                        }
                    )
                }
            }
            SettingSwitchRow("Ultra-Fast Accessibility Mode", "Skips screenshot uploads completely for <500ms tasks using live UI tree + OCR.", settings.ultraFastAccessibilityMode) { c ->
                app.agentController.updateSettings { it.copy(ultraFastAccessibilityMode = c) }
            }
            SettingSwitchRow("Smart Android Deep-Links", "Jumps directly to YouTube searches, Chrome lookups & Settings (saves 4-6 steps).", settings.deepLinksEnabled) { c ->
                app.agentController.updateSettings { it.copy(deepLinksEnabled = c) }
            }
            SettingSwitchRow("Show Animated Navigation Arrow", "Hardware 120fps gliding cursor before taps & scrolls.", settings.showPointerArrow) { c ->
                app.agentController.updateSettings { it.copy(showPointerArrow = c) }
            }
            Text("Arrow Glide Speed: ${settings.arrowGlideMs}ms", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CapsuleGhostButton("Snap (160ms)", onClick = { app.agentController.updateSettings { it.copy(arrowGlideMs = 160L) } })
                CapsuleGhostButton("Smooth (190ms)", onClick = { app.agentController.updateSettings { it.copy(arrowGlideMs = 190L) } })
                CapsuleGhostButton("Calm (260ms)", onClick = { app.agentController.updateSettings { it.copy(arrowGlideMs = 260L) } })
            }
            SettingSwitchRow("Check Each Step (check_steps)", "Verifies screen changed after actions; auto-retries with gesture tap.", settings.checkEachStep) { c ->
                app.agentController.updateSettings { it.copy(checkEachStep = c) }
            }
            SettingSwitchRow("On-Device ML Kit OCR Fallback", "Reads Latin & Hindi/Devanagari labels missed by Accessibility.", settings.useOcrFallback) { c ->
                app.agentController.updateSettings { it.copy(useOcrFallback = c) }
            }
            SettingSwitchRow("Set-of-Mark Visual Boxes", "Draws numbered [N] boxes on frames sent to Vision AI for high-accuracy tapping.", settings.setOfMarkEnabled) { c ->
                app.agentController.updateSettings { it.copy(setOfMarkEnabled = c) }
            }
            SettingSwitchRow("Repeat-Action Loop Guard", "Stops stuck loops when the screen doesn't change.", settings.loopGuardEnabled) { c ->
                app.agentController.updateSettings { it.copy(loopGuardEnabled = c) }
            }
            Text("Verification: ${settings.verificationMode.title}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VerificationMode.entries.forEach { vm ->
                    CapsuleGhostButton(vm.title, onClick = { app.agentController.updateSettings { it.copy(verificationMode = vm) } })
                }
            }
            Text("Control Pacing: ${settings.pacing.label}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ControlPacing.entries.forEach { p ->
                    CapsuleGhostButton(p.name.lowercase().replaceFirstChar { it.uppercase() }, onClick = { app.agentController.updateSettings { it.copy(pacing = p) } })
                }
            }
        }

        // 3. Voice, Floating Mic & Live Mode
        StationeryCard {
            Text("3. Voice, Floating Mic & Live Mode", style = MaterialTheme.typography.titleMedium)
            SettingSwitchRow("Minimize App on Start", "Moves SkyDive to background after Start so your phone screen stays clean.", settings.minimizeOnStart) { c ->
                app.agentController.updateSettings { it.copy(minimizeOnStart = c) }
            }
            SettingSwitchRow("Hands-Free Auto-Reopen", "Automatically reopens mic after each task (Off = calm Tap-ON/OFF Mic orb).", settings.handsFreeContinuous) { c ->
                app.agentController.updateSettings { it.copy(handsFreeContinuous = c) }
            }
            SettingSwitchRow("Live Mode (Voice + Screen)", "Continuous voice + screen observation across all AI providers.", settings.liveModeEnabled) { c ->
                app.agentController.setLiveMode(c)
            }
            SettingSwitchRow("Wide Pause Tolerance (2.5s)", "Lets you finish long multi-step sentences in Hindi/Hinglish/English.", settings.wideEndpointing) { c ->
                app.agentController.updateSettings { it.copy(wideEndpointing = c) }
            }
            SettingSwitchRow("Spoken Replies", "Reads concise answers aloud via system voice (interruptible).", settings.spokenReplies) { c ->
                app.agentController.updateSettings { it.copy(spokenReplies = c) }
            }
            SettingSwitchRow("Auto-Mute Mic in Settings", "Pauses mic automatically while editing Settings.", settings.autoMuteInSettings) { c ->
                app.agentController.updateSettings { it.copy(autoMuteInSettings = c) }
            }
            SettingSwitchRow("Volume Down x2 Kill Switch", "Double-press Volume Down within 1s to abort instantly.", settings.volumeKillSwitchEnabled) { c ->
                app.agentController.updateSettings { it.copy(volumeKillSwitchEnabled = c) }
            }
            Text("Voice Engine: ${settings.voiceEngineMode.label}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VoiceEngineMode.entries.forEach { ve ->
                    CapsuleGhostButton(
                        when (ve) {
                            VoiceEngineMode.AUTO -> "Auto"
                            VoiceEngineMode.STREAMING_STITCHER -> "Stitcher"
                            VoiceEngineMode.VAD_AUDIO -> "Audio VAD"
                        },
                        onClick = { app.agentController.updateSettings { it.copy(voiceEngineMode = ve) } }
                    )
                }
            }
            Text("STT Engine: ${settings.sttMode.label}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SttMode.entries.forEach { m ->
                    CapsuleGhostButton(m.name.lowercase().replace("_", " ").replaceFirstChar { it.uppercase() }, onClick = {
                        app.agentController.updateSettings { it.copy(sttMode = m) }
                    })
                }
            }
            Text("Language: ${settings.sttLanguage}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("auto", "en", "hi", "hi-Latn", "es", "pt-BR").forEach { code ->
                    CapsuleGhostButton(code, onClick = { app.agentController.updateSettings { it.copy(sttLanguage = code) } })
                }
            }
        }

        // 4. Safety, 3 Approval Tiers, Per-App Privacy & App Memory
        StationeryCard {
            Text("4. Safety, Privacy & App Memory", style = MaterialTheme.typography.titleMedium)
            Text("Approval Tier: ${settings.approvalTier.title}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ApprovalTier.entries.forEach { tier ->
                    CapsuleGhostButton(
                        if (settings.approvalTier == tier) "${tier.title} ✓" else tier.title,
                        onClick = { app.agentController.updateSettings { it.copy(approvalTier = tier) } }
                    )
                }
            }
            Text("Hard Safety Floor ALWAYS asks in ALL tiers (payments/UPI, logins, OTPs, signatures, sending, deleting, system perms). Turbo resets to Smart on Stop/restart.", fontSize = 11.5.sp, color = SkyDiveColors.AccentTeal)
            SettingSwitchRow("Hide passwords & password managers", "Blacks out password fields & manager apps before capture.", settings.hidePasswordsAndManagers) { c ->
                app.agentController.updateSettings { it.copy(hidePasswordsAndManagers = c) }
            }

            // Per-App Privacy Rules (Allow / Observe Only / Exclude)
            Text("Per-App Privacy Rules (${settings.appPrivacyRules.size})", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.Ink)
            settings.appPrivacyRules.forEach { (pkg, rule) ->
                Text("• $pkg → ${rule.label}", fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
            }
            OutlinedTextField(value = rulePkg, onValueChange = { rulePkg = it }, label = { Text("Package name (e.g. com.phonepe.app)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppPrivacyRule.entries.forEach { r ->
                    CapsuleGhostButton(if (ruleMode == r) "${r.label} ✓" else r.label, onClick = { ruleMode = r })
                }
            }
            CapsuleGhostButton("Save Privacy Rule", onClick = {
                if (rulePkg.isNotBlank()) {
                    app.agentController.updateSettings { it.copy(appPrivacyRules = it.appPrivacyRules + (rulePkg.trim() to ruleMode)) }
                    rulePkg = ""
                }
            })

            // Per-App Memory / Notes (sent ONLY when that app is foreground!)
            Text("Per-App Memory Notes (${settings.appNotes.size})", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.Ink)
            settings.appNotes.forEach { (pkg, note) ->
                Text("• $pkg: \"$note\"", fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
            }
            OutlinedTextField(value = notePkg, onValueChange = { notePkg = it }, label = { Text("App package (e.g. com.whatsapp)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = noteBody, onValueChange = { noteBody = it }, label = { Text("Rule (e.g. Keep replies short and polite)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            CapsuleGhostButton("Save App Note", onClick = {
                if (notePkg.isNotBlank() && noteBody.isNotBlank()) {
                    app.agentController.updateSettings { it.copy(appNotes = it.appNotes + (notePkg.trim() to noteBody.trim())) }
                    notePkg = ""; noteBody = ""
                }
            })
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

        // 6. Diagnostics, readiness.json, JSONL Traces & Crash Log
        StationeryCard {
            Text("6. Permissions & Diagnostics", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CapsuleGhostButton("Accessibility", onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
                CapsuleGhostButton("Overlay", onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) } })
                CapsulePrimaryButton("Self-Check", onClick = {
                    doctorResults = SkyDiveDoctor.run(context, settings, app.keyStore)
                    readinessText = SkyDiveDoctor.readSnapshot(context)
                    tracePreview = JsonlTraceLogger.readLatestTrace(context, 1200)
                    crashText = CrashLogger.readLast(context)
                })
                CapsuleGhostButton(
                    if (brainVerify.checking) "Testing…" else "Test Brain",
                    enabled = !brainVerify.checking,
                    onClick = { app.agentController.verifyAiBrain() }
                )
            }
            if (brainVerify.message.isNotBlank()) {
                Text(brainVerify.message, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (brainVerify.ok == true) SkyDiveColors.AccentTeal else SkyDiveColors.ErrorCrimson)
            }
            doctorResults.forEach { chk ->
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    StatusPill(chk.name, chk.ok)
                    Text(chk.detail, fontSize = 11.sp, color = SkyDiveColors.CardSoftInk)
                }
            }
            if (readinessText.isNotBlank()) {
                Text("readiness.json (privacy-safe status):", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.AccentTeal)
                Text(readinessText.take(450), fontSize = 10.sp, color = SkyDiveColors.SoftInk)
            }
            if (tracePreview.isNotBlank()) {
                Text("Latest JSONL Run Trace (redacted):", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.Ink)
                Text(tracePreview.take(450), fontSize = 10.sp, color = SkyDiveColors.SoftInk)
                CapsuleGhostButton("Clear Traces", onClick = { JsonlTraceLogger.clearAll(context); tracePreview = "" })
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

        // 7. Backup & Seamless Zero-Uninstall Updates
        StationeryCard {
            Text("7. Backup & Updates", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CapsuleGhostButton("Copy Backup JSON", onClick = {
                    clipboard.setText(AnnotatedString(app.keyStore.exportSettingsJson()))
                    backupStatus = "Copied key-free settings backup to clipboard."
                })
                CapsuleGhostButton("Restore from Clipboard", onClick = {
                    val clip = clipboard.getText()?.text.orEmpty()
                    val res = app.keyStore.importSettingsJson(clip)
                    backupStatus = if (res.isSuccess) {
                        res.getOrNull()?.let { imported -> app.agentController.updateSettings { imported } }
                        "Settings restored (API keys kept untouched)."
                    } else "Invalid JSON backup."
                })
            }
            if (backupStatus.isNotBlank()) Text(backupStatus, fontSize = 11.5.sp, color = SkyDiveColors.AccentTeal)

            Text("SkyDive v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) • ${BuildConfig.APPLICATION_ID}", style = MaterialTheme.typography.bodySmall)
            Text("Signed with our permanent release keystore — updates install cleanly in-place with zero uninstall.", fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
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
