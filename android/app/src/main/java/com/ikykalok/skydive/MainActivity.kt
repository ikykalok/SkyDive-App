package com.ikykalok.skydive

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.ikykalok.skydive.platform.capture.ScreenCaptureService
import com.ikykalok.skydive.ui.screens.HomeScreen
import com.ikykalok.skydive.ui.screens.SettingsScreen
import com.ikykalok.skydive.ui.theme.SkyDiveTheme

/**
 * Crash-safe MainActivity (`SkyDive v1.0.3`):
 * - Requests POST_NOTIFICATIONS + RECORD_AUDIO cleanly.
 * - Starts MediaProjection ONLY after RESULT_OK (zero Android 14/15 SecurityException!).
 * - Starts Hands-Free Voice ONLY AFTER the MediaProjection dialog finishes so the system
 *   popup never steals audio/window focus or kills SpeechRecognizer!
 * - Privacy auto-mute pauses mic whenever Settings opens.
 */
class MainActivity : ComponentActivity() {

    private var startVoiceAfterCapture = false

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenCaptureService.start(this, result.resultCode, result.data)
        }
        if (startVoiceAfterCapture) {
            startVoiceAfterCapture = false
            val app = application as SkyDiveApplication
            app.agentController.startFloatingSession()
            if (app.agentController.currentSettings().minimizeOnStart) {
                runCatching { moveTaskToBack(true) }
            }
        }
    }

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SkyDiveApplication
        requestBasicRuntimePermissions()

        setContent {
            SkyDiveTheme {
                var screen by remember { mutableStateOf("home") }

                when (screen) {
                    "settings" -> SettingsScreen(
                        app = app,
                        onBack = { screen = "home" }
                    )
                    else -> HomeScreen(
                        app = app,
                        onOpenSettings = {
                            if (app.agentController.currentSettings().autoMuteInSettings) {
                                app.agentController.pauseListeningForPrivacy()
                            }
                            screen = "settings"
                        },
                        onStartSession = { requestCaptureThenStartSession(app) }
                    )
                }
            }
        }
    }

    private fun requestBasicRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            runCatching { permissionsLauncher.launch(needed.toTypedArray()) }
        }
    }

    private fun requestCaptureThenStartSession(app: SkyDiveApplication) {
        if (ScreenCaptureService.isCapturing) {
            app.agentController.startFloatingSession()
            if (app.agentController.currentSettings().minimizeOnStart) {
                runCatching { moveTaskToBack(true) }
            }
            return
        }
        startVoiceAfterCapture = true
        runCatching {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
        }.onFailure {
            startVoiceAfterCapture = false
            app.agentController.startFloatingSession()
            if (app.agentController.currentSettings().minimizeOnStart) {
                runCatching { moveTaskToBack(true) }
            }
        }
    }
}
