package com.ikykalok.skydive

import android.app.Activity
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ikykalok.skydive.platform.capture.ScreenCaptureService
import com.ikykalok.skydive.ui.screens.HomeScreen
import com.ikykalok.skydive.ui.screens.OnboardingScreen
import com.ikykalok.skydive.ui.screens.SettingsScreen
import com.ikykalok.skydive.ui.theme.SkyDiveTheme

/**
 * SkyDive Main Activity — hosts Warm Stationery Light-Theme Compose UI
 * (Onboarding -> Home -> Settings) and launches MediaProjection screen capture.
 */
class MainActivity : ComponentActivity() {

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenCaptureService.start(this, result.resultCode, result.data!!)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SkyDiveApplication

        setContent {
            SkyDiveTheme {
                var screen by remember {
                    mutableStateOf(
                        if (app.agentController.currentSettings().onboardingComplete) "home" else "onboarding"
                    )
                }

                when (screen) {
                    "onboarding" -> OnboardingScreen(
                        app = app,
                        onFinish = { screen = "home" }
                    )
                    "settings" -> SettingsScreen(
                        app = app,
                        onBack = { screen = "home" }
                    )
                    else -> HomeScreen(
                        app = app,
                        onOpenSettings = { screen = "settings" },
                        onRequestScreenCapture = { requestMediaProjection() }
                    )
                }
            }
        }
    }

    private fun requestMediaProjection() {
        if (ScreenCaptureService.isCapturing) return
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
    }
}
