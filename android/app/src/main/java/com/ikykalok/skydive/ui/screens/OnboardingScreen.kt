package com.ikykalok.skydive.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.providers.ApiAutoDetector
import com.ikykalok.skydive.core.providers.DetectionResult
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import com.ikykalok.skydive.ui.components.CapsuleGhostButton
import com.ikykalok.skydive.ui.components.CapsulePrimaryButton
import com.ikykalok.skydive.ui.components.StationeryCard
import com.ikykalok.skydive.ui.components.StatusPill
import com.ikykalok.skydive.ui.theme.SkyDiveColors
import kotlinx.coroutines.launch

/**
 * Simple 2-step beginner-friendly Onboarding:
 * Step 1: Connect ANY AI API (1-field smart auto-detect + FreeLLMAPI / Ollama / Demo quick chips).
 * Step 2: Plain-English disclosure + 1-tap permission buttons + safe Dry-run test.
 */
@Composable
fun OnboardingScreen(
    app: SkyDiveApplication,
    onFinish: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(1) }

    var apiKey by remember { mutableStateOf("") }
    var serverUrl by remember { mutableStateOf("") }
    var showServerField by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<DetectionResult?>(null) }

    var disclosureChecked by remember { mutableStateOf(app.agentController.currentSettings().disclosureAccepted) }
    var micGranted by remember { mutableStateOf(false) }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        micGranted = ok
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SkyDiveColors.PaperBg)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Text("SkyDive", style = MaterialTheme.typography.displayLarge)
        Text(
            text = "Step $step of 2 — " + if (step == 1) "Connect Any AI" else "Permissions & Ready",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = SkyDiveColors.AccentTeal
        )

        if (step == 1) {
            StationeryCard {
                Text("Paste your API key", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Works with OpenAI, Anthropic, Gemini, OpenRouter, Groq, DeepSeek, Mistral, xAI, NVIDIA, FreeLLMAPI, Ollama, LM Studio, or any custom endpoint. SkyDive detects the provider automatically.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; testResult = null },
                    label = { Text("API Key (optional for local servers)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CapsuleGhostButton("FreeLLMAPI", onClick = {
                        showServerField = true
                        serverUrl = "http://127.0.0.1:31415/v1"
                    })
                    CapsuleGhostButton("Ollama", onClick = {
                        showServerField = true
                        serverUrl = "http://127.0.0.1:11434/v1"
                    })
                    CapsuleGhostButton("Demo", onClick = {
                        app.agentController.updateSettings {
                            it.copy(providerId = "fake", baseUrl = "", plannerSpec = "fake:demo", deciderSpec = "local")
                        }
                        testResult = DetectionResult(
                            ok = true, providerId = "fake", displayName = "Demo (Offline)",
                            baseUrl = "", plannerSpec = "fake:demo", deciderSpec = "local",
                            sttSpec = "on-device", latencyMs = 0, message = "Safe Dry-run mode ready."
                        )
                    })
                }
                TextButton(onClick = { showServerField = !showServerField }) {
                    Text(if (showServerField) "Hide Custom / Local Server URL" else "Custom / Local Server URL")
                }
                if (showServerField) {
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it; testResult = null },
                        label = { Text("Server Base URL (e.g. http://192.168.1.10:31415/v1)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                CapsulePrimaryButton(
                    text = if (testing) "Testing…" else "Test & Connect",
                    enabled = !testing,
                    onClick = {
                        testing = true
                        scope.launch {
                            val res = ApiAutoDetector.detectAndTest(app.agentController.llmClient.httpClient, apiKey, serverUrl)
                            testResult = res
                            testing = false
                            if (res.ok) {
                                if (apiKey.isNotBlank()) app.keyStore.saveApiKey(res.providerId, apiKey)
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
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                testResult?.let { res ->
                    StationeryCard(
                        containerColor = if (res.ok) SkyDiveColors.CardActive else SkyDiveColors.Blush,
                        borderColor = if (res.ok) SkyDiveColors.AccentTeal else SkyDiveColors.ErrorCrimson
                    ) {
                        Text(
                            text = res.summaryBadge(),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (res.ok) SkyDiveColors.AccentTeal else SkyDiveColors.ErrorCrimson
                        )
                        val detail = if (res.ok) res.message else res.fixHint
                        if (detail.isNotBlank()) {
                            Text(detail, fontSize = 12.sp, color = SkyDiveColors.Ink)
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                CapsulePrimaryButton(
                    text = "Continue",
                    enabled = testResult?.ok == true,
                    onClick = { step = 2 }
                )
            }
        } else {
            val s = app.agentController.currentSettings()
            StationeryCard {
                Text("What leaves your phone", style = MaterialTheme.typography.titleMedium)
                Text(
                    "SkyDive sends your screen frames, visible app controls, and voice commands ONLY to your selected provider (${s.providerId}: ${s.plannerSpec}). Password fields and password managers are blocked and blacked out automatically. There is no SkyDive server.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = disclosureChecked,
                        onCheckedChange = {
                            disclosureChecked = it
                            app.agentController.updateSettings { cur -> cur.copy(disclosureAccepted = it) }
                        },
                        colors = CheckboxDefaults.colors(checkedColor = SkyDiveColors.AccentTeal)
                    )
                    Text("I understand and want to continue", fontSize = 13.sp, color = SkyDiveColors.Ink)
                }
            }

            StationeryCard {
                Text("Quick permissions", style = MaterialTheme.typography.titleMedium)
                PermissionActionRow(
                    label = "Accessibility Control",
                    granted = SkyDiveAccessibilityService.instance != null,
                    buttonText = "Enable"
                ) {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                PermissionActionRow(
                    label = "Top Floating HUD",
                    granted = Settings.canDrawOverlays(context),
                    buttonText = "Allow"
                ) {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    )
                }
                PermissionActionRow(
                    label = "Microphone",
                    granted = micGranted,
                    buttonText = "Grant"
                ) {
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                CapsuleGhostButton("Back", onClick = { step = 1 })
                CapsulePrimaryButton(
                    text = "Start SkyDive",
                    enabled = disclosureChecked || s.providerId == "fake",
                    onClick = {
                        app.agentController.updateSettings {
                            it.copy(onboardingComplete = true, disclosureAccepted = true)
                        }
                        onFinish()
                    }
                )
            }
        }
    }
}

@Composable
private fun PermissionActionRow(
    label: String,
    granted: Boolean,
    buttonText: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        StatusPill(label = label, ok = granted, onClick = onClick)
        CapsuleGhostButton(text = if (granted) "Done" else buttonText, onClick = onClick)
    }
}
