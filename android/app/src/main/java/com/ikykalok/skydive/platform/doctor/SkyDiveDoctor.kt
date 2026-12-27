package com.ikykalok.skydive.platform.doctor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.ikykalok.skydive.core.config.SkyDiveSettings
import com.ikykalok.skydive.core.storage.SecureKeyStore
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import com.ikykalok.skydive.platform.capture.ScreenCaptureService

data class DoctorCheck(
    val name: String,
    val ok: Boolean,
    val detail: String,
    val fixHint: String = ""
)

/**
 * Plain-English diagnostic runner checking every SkyDive permission & configuration.
 */
object SkyDiveDoctor {
    fun run(context: Context, settings: SkyDiveSettings, keyStore: SecureKeyStore): List<DoctorCheck> {
        val axOk = SkyDiveAccessibilityService.instance != null
        val overlayOk = Settings.canDrawOverlays(context)
        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val capOk = ScreenCaptureService.isCapturing
        val keyOk = settings.providerId in setOf("fake", "ollama", "lmstudio", "vllm", "llamacpp", "freellmapi") ||
            keyStore.hasApiKey(settings.providerId)

        return listOf(
            DoctorCheck(
                name = "AI Provider",
                ok = keyOk,
                detail = if (keyOk) "${settings.plannerSpec} configured" else "Missing API key for ${settings.providerId}",
                fixHint = "Open Settings > API & Models and paste your key."
            ),
            DoctorCheck(
                name = "Accessibility Control",
                ok = axOk,
                detail = if (axOk) "Enabled (node control & gestures ready)" else "Not enabled",
                fixHint = "Tap Enable Accessibility and turn on SkyDive Screen Control."
            ),
            DoctorCheck(
                name = "Top Floating HUD",
                ok = overlayOk,
                detail = if (overlayOk) "Allowed (display over other apps)" else "Permission needed",
                fixHint = "Allow Display over other apps so SkyDive can show its top response bar."
            ),
            DoctorCheck(
                name = "Microphone",
                ok = micOk,
                detail = if (micOk) "Granted" else "Not granted",
                fixHint = "Allow Microphone permission for voice commands."
            ),
            DoctorCheck(
                name = "Screen Vision",
                ok = capOk,
                detail = if (capOk) "Streaming changed frames" else "Not active (starts when you tap Start)",
                fixHint = "Tap Start on the home screen to share screen frames."
            ),
            DoctorCheck(
                name = "Privacy Disclosure",
                ok = settings.disclosureAccepted,
                detail = if (settings.disclosureAccepted) "Accepted" else "Pending first-run acceptance",
                fixHint = "Complete Onboarding step 2 to confirm what is sent."
            )
        )
    }
}
