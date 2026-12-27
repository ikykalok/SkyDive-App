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
import com.ikykalok.skydive.core.safety.SafetyGate
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Foreground Service (mediaProjection|microphone) streaming changed screen frames:
 * - Lightweight grid diffing on a background HandlerThread (only encodes/stores when screen changes!).
 * - Private Mode: blacks out frames whenever foreground app != selected app.
 * - Password Redaction: blacks out password field rects and major password manager apps.
 * - Persistent notification with instant one-tap Stop action.
 */
class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var previousGrid: IntArray? = null
    @Volatile
    private var screenInteractive: Boolean = true
    private val maskPaint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> screenInteractive = false
                Intent.ACTION_SCREEN_ON -> screenInteractive = true
            }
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
        var isCapturing: Boolean = false
            private set

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SkyDiveApplication.maybeInstance()?.agentController?.stopActiveRun()
            stopSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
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
        }
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (resultCode == Activity.RESULT_OK && data != null) {
            beginProjection(resultCode, data)
        }
        return START_NOT_STICKY
    }

    private fun beginProjection(resultCode: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data) ?: return
        mediaProjection = projection

        val metrics = resources.displayMetrics
        val scale = (720f / metrics.widthPixels.coerceAtLeast(1)).coerceAtMost(1f)
        val w = (metrics.widthPixels * scale).toInt().coerceAtLeast(360)
        val h = (metrics.heightPixels * scale).toInt().coerceAtLeast(640)

        workerThread = HandlerThread("SkyDiveCapture").also { it.start() }
        workerHandler = Handler(workerThread!!.looper)

        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val img = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    processImage(img, w, h, metrics.widthPixels, metrics.heightPixels)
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
        if (!screenInteractive) return // Smart battery guard: skip encoding while screen is off
        val plane = img.planes[0]
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val rowPadding = rowStride - pixelStride * w
        val bmp = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(plane.buffer)
        val cropped = if (rowPadding > 0) Bitmap.createBitmap(bmp, 0, 0, w, h).also { bmp.recycle() } else bmp

        val settings = SkyDiveApplication.maybeInstance()?.agentController?.currentSettings()
        val fgPkg = SkyDiveAccessibilityService.currentForegroundPackage

        // Private Mode / Password Manager blackout
        val hideWholeFrame = (settings?.privateModeEnabled == true &&
            settings.privateAppPackage.isNotBlank() &&
            !fgPkg.equals(settings.privateAppPackage, ignoreCase = true)) ||
            (settings?.hidePasswordsAndManagers != false && SafetyGate.isPasswordManager(fgPkg))

        if (hideWholeFrame) {
            val canvas = Canvas(cropped)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)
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

        // Changed-frame diffing (16x16 grid luma delta)
        val grid = sampleGrid(cropped)
        val prev = previousGrid
        val threshold = settings?.frameDiffThreshold ?: 1.5f
        if (prev != null && !hasSignificantChange(prev, grid, threshold)) {
            cropped.recycle()
            return
        }
        previousGrid = grid

        val quality = (settings?.jpegQuality ?: 70).coerceIn(30, 95)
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
        val meanDiff = total.toFloat() / prev.size
        return meanDiff >= threshold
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
            .setContentTitle("SkyDive is active")
            .setContentText("Tap Stop to end capture and pause immediately.")
            .setContentIntent(openPi)
            .addAction(0, getString(R.string.notif_stop), stopPi)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isCapturing = false
        latestJpegFrame = null
        runCatching { unregisterReceiver(screenStateReceiver) }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        workerThread?.quitSafely()
        super.onDestroy()
    }
}
