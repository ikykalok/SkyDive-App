package com.ikykalok.skydive.platform.doctor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.ikykalok.skydive.core.config.SkyDiveSettings
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.core.storage.SecureKeyStore
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import com.ikykalok.skydive.platform.capture.ScreenCaptureService
import com.ikykalok.skydive.platform.overlay.TopHudOverlayService

data class DoctorCheck(
    val name: String,
    val ok: Boolean,
    val detail: String,
    val fixHint: String = ""
)

object SkyDiveDoctor {
    fun run(context: Context, settings: SkyDiveSettings, keyStore: SecureKeyStore): List<DoctorCheck> {
        val axOk = SkyDiveAccessibilityService.instance != null
        val overlayOk = Settings.canDrawOverlays(context)
        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val apiOk = settings.apiConnected && settings.providerId.isNotBlank()
        val hasCrash = CrashLogger.readLast(context).isNotBlank()

        return listOf(
            DoctorCheck(
                name = "AI Connection",
                ok = apiOk,
                detail = if (apiOk) "${settings.providerDisplayName} • ${settings.modelId} (${settings.lastLatencyMs}ms)" else "Not connected",
                fixHint = "Paste your API key on Home and tap Connect."
            ),
            DoctorCheck(
                name = "Accessibility",
                ok = axOk,
                detail = if (axOk) "Ready (#N control + gestures)" else "Disabled",
                fixHint = "Enable SkyDive Screen Control in Accessibility Settings."
            ),
            DoctorCheck(
                name = "Floating HUD & Arrow",
                ok = overlayOk,
                detail = if (overlayOk) (if (TopHudOverlayService.isRunning) "Active on screen" else "Allowed") else "Permission needed",
                fixHint = "Allow Display over other apps."
            ),
            DoctorCheck(
                name = "Microphone",
                ok = micOk,
                detail = if (micOk) "Granted" else "Permission needed",
                fixHint = "Allow Microphone for voice commands."
            ),
            DoctorCheck(
                name = "Screen Vision",
                ok = ScreenCaptureService.isCapturing,
                detail = if (ScreenCaptureService.isCapturing) "Active (clean frames)" else "Optional (Accessibility mode active)",
                fixHint = "Tap Start SkyDive to enable screen capture."
            ),
            DoctorCheck(
                name = "Crash Log",
                ok = !hasCrash,
                detail = if (hasCrash) "Last crash saved — tap View Crash Log" else "Clean (zero crashes)",
                fixHint = "Share the scrubbed crash log if anything fails."
            )
        )
    }
}
