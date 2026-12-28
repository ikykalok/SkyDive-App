package com.ikykalok.skydive.platform.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.ikykalok.skydive.MainActivity
import com.ikykalok.skydive.R
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.config.AppPrivacyRule
import com.ikykalok.skydive.core.safety.SafetyGate
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import com.ikykalok.skydive.platform.overlay.TopHudOverlayService
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Android 14/15-compliant MediaProjection Screen Capture Service:
 * - Strictly starts foreground service ONLY when valid RESULT_OK + Intent data arrive.
 * - Registers MediaProjection.Callback BEFORE createVirtualDisplay() (mandatory on API 34/35!).
 * - Supports HUD & Arrow self-exclusion (DeskDive pattern) so the AI never clicks its own UI.
 * - Supports close-up region crop (OpenSky inspect X Y W H).
 * - Smart battery guard pauses encoding when screen is off.
 * - Gracefully degrades to Accessibility-Tree mode if capture is revoked or denied.
 */
class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var previousGrid: IntArray? = null
    private var lastProcessedMs: Long = 0L
    @Volatile
    private var screenInteractive: Boolean = true
    private var receiverRegistered = false
    private val maskPaint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> screenInteractive = false
                Intent.ACTION_SCREEN_ON -> screenInteractive = true
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            cleanupProjection()
            stopSelf()
        }
    }

    companion object {
        const val CHANNEL_ID = "skydive_capture_channel"
        const val NOTIF_ID = 4101
        const val ACTION_START = "com.ikykalok.skydive.ACTION_START_CAPTURE"
        const val ACTION_STOP = "com.ikykalok.skydive.ACTION_STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        @Volatile
        var latestJpegFrame: ByteArray? = null
            private set

        @Volatile
        var latestFrameHash: Int = 0
            private set

        @Volatile
        var isCapturing: Boolean = false
            private set

        @Volatile
        var captureWidth: Int = 720
            private set

        @Volatile
        var captureHeight: Int = 1600
            private set

        /** Safe launcher: silently skips if intent data missing (never triggers SecurityException). */
        fun start(context: Context, resultCode: Int, data: Intent?) {
            if (resultCode != Activity.RESULT_OK || data == null) return
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { CrashLogger.record(context, "CaptureServiceStart", it) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ScreenCaptureService::class.java)) }
        }

        /** OpenSky-inspired close-up high-res crop from the latest frame. */
        fun cropRegion(x: Float, y: Float, w: Float, h: Float, screenW: Int, screenH: Int): ByteArray? {
            val bytes = latestJpegFrame ?: return null
            return runCatching {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                val sx = bmp.width.toFloat() / screenW.coerceAtLeast(1)
                val sy = bmp.height.toFloat() / screenH.coerceAtLeast(1)
                val left = (x * sx).toInt().coerceIn(0, (bmp.width - 16).coerceAtLeast(0))
                val top = (y * sy).toInt().coerceIn(0, (bmp.height - 16).coerceAtLeast(0))
                val cw = (w * sx).toInt().coerceIn(16, bmp.width - left)
                val ch = (h * sy).toInt().coerceIn(16, bmp.height - top)
                val cropped = Bitmap.createBitmap(bmp, left, top, cw, ch)
                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, 85, out)
                cropped.recycle()
                bmp.recycle()
                out.toByteArray()
            }.getOrNull()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            SkyDiveApplication.maybeInstance()?.agentController?.stopActiveRun()
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        // Android 14/15 strict rule: NEVER call startForeground(MEDIA_PROJECTION) without RESULT_OK + data!
        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            ensureNotificationChannel()
            val notif = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            registerScreenReceiver()
            beginProjection(resultCode, data)
        } catch (e: Exception) {
            CrashLogger.record(this, "ScreenCaptureStart", e)
            isCapturing = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenStateReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    private fun beginProjection(resultCode: Int, data: Intent) {
        cleanupProjection()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        mediaProjection = projection

        val metrics = resources.displayMetrics
        val scale = (540f / metrics.widthPixels.coerceAtLeast(1)).coerceAtMost(1f)
        val w = (metrics.widthPixels * scale).toInt().coerceAtLeast(360)
        val h = (metrics.heightPixels * scale).toInt().coerceAtLeast(640)
        captureWidth = w
        captureHeight = h

        workerThread = HandlerThread("SkyDiveCapture").also { it.start() }
        workerHandler = Handler(workerThread!!.looper)

        // Android 14/15 MANDATORY: register callback BEFORE createVirtualDisplay()!
        projection.registerCallback(projectionCallback, workerHandler)

        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val img = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (now - lastProcessedMs >= 250L) {
                        lastProcessedMs = now
                        processImage(img, w, h, metrics.widthPixels, metrics.heightPixels)
                    }
                } catch (e: Exception) {
                    CrashLogger.record(this@ScreenCaptureService, "FrameProcess", e)
                } finally {
                    img.close()
                }
            }, workerHandler)
        }

        virtualDisplay = projection.createVirtualDisplay(
            "SkyDiveScreen",
            w, h, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            workerHandler
        )
        isCapturing = true
    }

    private fun processImage(img: android.media.Image, w: Int, h: Int, screenW: Int, screenH: Int) {
        if (!screenInteractive) return
        // DeskDive self-exclusion: skip capturing while HUD/Arrow is briefly hidden or mark clean
        if (TopHudOverlayService.isCapturingCleanFrame) return

        val plane = img.planes[0]
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val rowPadding = rowStride - pixelStride * w
        val bmp = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(plane.buffer)
        val cropped = if (rowPadding > 0) Bitmap.createBitmap(bmp, 0, 0, w, h).also { bmp.recycle() } else bmp

        val settings = SkyDiveApplication.maybeInstance()?.agentController?.currentSettings()
        val fgPkg = SkyDiveAccessibilityService.currentForegroundPackage

        val hideWholeFrame = (settings != null && SafetyGate.privacyRuleFor(fgPkg, settings) == AppPrivacyRule.EXCLUDE) ||
            (settings?.hidePasswordsAndManagers != false && SafetyGate.isPasswordManager(fgPkg))

        if (hideWholeFrame) {
            Canvas(cropped).drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)
        } else if (settings?.hidePasswordsAndManagers != false) {
            val pwRects = SkyDiveAccessibilityService.passwordRects
            if (pwRects.isNotEmpty()) {
                val canvas = Canvas(cropped)
                val sx = w.toFloat() / screenW.coerceAtLeast(1)
                val sy = h.toFloat() / screenH.coerceAtLeast(1)
                pwRects.forEach { r ->
                    canvas.drawRect(r.left * sx, r.top * sy, r.right * sx, r.bottom * sy, maskPaint)
                }
            }
        }

        val grid = sampleGrid(cropped)
        val prev = previousGrid
        val threshold = settings?.frameDiffThreshold ?: 1.5f
        if (prev != null && !hasSignificantChange(prev, grid, threshold)) {
            cropped.recycle()
            return
        }
        previousGrid = grid
        latestFrameHash = grid.contentHashCode()

        val quality = (settings?.jpegQuality ?: 55).coerceIn(30, 92)
        val out = ByteArrayOutputStream()
        cropped.compress(Bitmap.CompressFormat.JPEG, quality, out)
        latestJpegFrame = out.toByteArray()
        cropped.recycle()
    }

    private fun sampleGrid(bmp: Bitmap): IntArray {
        val small = Bitmap.createScaledBitmap(bmp, 16, 16, true)
        val pixels = IntArray(256)
        small.getPixels(pixels, 0, 16, 0, 0, 16, 16)
        small.recycle()
        return IntArray(256) { i ->
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            (r * 3 + g * 6 + b) / 10
        }
    }

    private fun hasSignificantChange(prev: IntArray, next: IntArray, threshold: Float): Boolean {
        var total = 0L
        for (i in prev.indices) total += abs(prev[i] - next[i])
        return (total.toFloat() / prev.size) >= threshold
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_tile)
            .setContentTitle("SkyDive Screen Vision Active")
            .setContentText("Tap Stop to pause screen sharing immediately.")
            .setContentIntent(openPi)
            .addAction(0, getString(R.string.notif_stop), stopPi)
            .setOngoing(true)
            .build()
    }

    private fun cleanupProjection() {
        isCapturing = false
        latestJpegFrame = null
        previousGrid = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null
        runCatching { workerThread?.quitSafely() }
        workerThread = null
        workerHandler = null
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            receiverRegistered = false
        }
        cleanupProjection()
        super.onDestroy()
    }
}
