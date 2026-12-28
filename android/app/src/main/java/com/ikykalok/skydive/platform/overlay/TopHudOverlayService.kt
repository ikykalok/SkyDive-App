package com.ikykalok.skydive.platform.overlay

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.ikykalok.skydive.MainActivity
import com.ikykalok.skydive.R
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.agent.AgentUiState
import com.ikykalok.skydive.core.agent.GuideAnnotation
import com.ikykalok.skydive.core.agent.HudPhase
import com.ikykalok.skydive.core.commands.GridState
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.platform.accessibility.UiElementNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * SkyDive v1.0.5 Minimal Single Floating Mic Orb + 120fps Hardware-Accelerated Arrow Overlay:
 * 1. Zero permanent bulky top bar: shows ONE sleek draggable 56dp Floating Mic ON/OFF button
 *    snapping cleanly to screen edges (long-press 0.5s for "Open App" / "Exit").
 * 2. Contextual auto-hiding top whisper/status toast ONLY while listening, working, or done.
 * 3. Zero-redraw 120fps Hardware Pointer: `setWillNotDraw(true)` FrameLayout + GPU-cached
 *    `ImageView` driven exclusively via AndroidX `SpringAnimation(TRANSLATION_X / TRANSLATION_Y)`.
 *    Zero per-frame `onDraw()` across 2.6M screen pixels!
 */
class TopHudOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager

    private var pointerLayer: SkyDivePointerLayer? = null
    private var micOrbRoot: FrameLayout? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private lateinit var orbPulseRing: View
    private lateinit var orbProgressRing: View
    private var orbSpinner: ObjectAnimator? = null
    private lateinit var orbBtnView: MicOrbButtonView

    private var orbMenuRoot: LinearLayout? = null
    private var orbMenuParams: WindowManager.LayoutParams? = null

    private var topToastRoot: LinearLayout? = null
    private lateinit var toastHeaderText: TextView
    private lateinit var toastBodyText: TextView
    private lateinit var toastActionRow: LinearLayout
    private lateinit var cancelConfirmBtn: Button
    private lateinit var nowConfirmBtn: Button
    private var toastExpanded = false
    private var autoHideToastRunnable: Runnable? = null

    companion object {
        const val CHANNEL_ID = "skydive_hud_channel"
        const val NOTIF_ID = 4102
        const val ACTION_STOP = "com.ikykalok.skydive.HUD_STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isCapturingCleanFrame: Boolean = false
            private set

        @Volatile
        private var activeInstance: TopHudOverlayService? = null

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, TopHudOverlayService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            }.onFailure { CrashLogger.record(context, "TopHudStart", it) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, TopHudOverlayService::class.java)) }
        }

        /** Glides the GPU-layered cursor arrow smoothly at 60/120fps to (x, y). */
        fun animatePointerTap(x: Float, y: Float, label: String, durationMs: Long = 190L) {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.pointerLayer?.animateGlideTo(x, y, label, tapRipple = true, durationMs = durationMs)
            }
        }

        /** Glides the GPU cursor arrow from (x1, y1) across to (x2, y2). */
        fun animatePointerSwipe(x1: Float, y1: Float, x2: Float, y2: Float, label: String, durationMs: Long = 240L) {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.pointerLayer?.animateSwipe(x1, y1, x2, y2, label, durationMs = durationMs)
            }
        }

        /** Gently fades cursor out when idle so the screen stays completely clean. */
        fun parkPointerIdle() {
            val svc = activeInstance ?: return
            svc.mainHandler.post { svc.pointerLayer?.fadeOutWhenIdle(900L) }
        }

        /** Self-exclusion: hides Floating Mic, Toast & Pointer briefly during MediaProjection capture. */
        fun setCleanCaptureHidden(hidden: Boolean) {
            isCapturingCleanFrame = hidden
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                val vis = if (hidden) View.INVISIBLE else View.VISIBLE
                svc.pointerLayer?.visibility = vis
                svc.micOrbRoot?.visibility = vis
                if (hidden) {
                    svc.topToastRoot?.visibility = View.INVISIBLE
                } else {
                    svc.render(SkyDiveApplication.maybeInstance()?.agentController?.uiState?.value ?: return@post)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SkyDiveApplication.maybeInstance()?.agentController?.stopActiveRun()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureNotificationChannel()
        val notif = buildNotification()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }.onFailure { CrashLogger.record(this, "HudStartForeground", it) }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        buildPointerLayer()
        buildContextualTopToast()
        buildFloatingMicOrb()
        buildOrbLongPressMenu()
        isRunning = true
        observeState()
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    private fun dpF(v: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun buildPointerLayer() {
        val layer = SkyDivePointerLayer(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        runCatching {
            windowManager.addView(layer, params)
            pointerLayer = layer
        }.onFailure { CrashLogger.record(this, "AddPointerLayer", it) }
    }

    /**
     * Compact, auto-hiding contextual status / whisper / confirmation bubble near top-center.
     * Hidden completely when SkyDive is IDLE so the screen stays 100% uncluttered!
     */
    private fun buildContextualTopToast() {
        val app = SkyDiveApplication.maybeInstance()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            elevation = dpF(8f)
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5FAF8F0"))
                cornerRadius = dpF(20f)
                setStroke(dp(1), Color.parseColor("#2A282524"))
            }
        }

        toastHeaderText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#2A2825"))
            textSize = 13f
            maxLines = 2
            setOnClickListener {
                if (toastBodyText.text.isNotBlank()) {
                    toastExpanded = !toastExpanded
                    toastBodyText.visibility = if (toastExpanded) View.VISIBLE else View.GONE
                }
            }
        }
        root.addView(toastHeaderText)

        toastBodyText = TextView(this).apply {
            setTextColor(Color.parseColor("#4B453D"))
            textSize = 12f
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
            maxLines = 5
        }
        root.addView(toastBodyText)

        toastActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        cancelConfirmBtn = makeCapsuleBtn("Cancel", "#EFEADF", "#2A2825").apply {
            setOnClickListener { app?.agentController?.confirmPending(false) }
        }
        nowConfirmBtn = makeCapsuleBtn("Allow", "#034F46", "#FFFFFF").apply {
            setOnClickListener { app?.agentController?.confirmPending(true) }
        }
        toastActionRow.addView(cancelConfirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(8) })
        toastActionRow.addView(nowConfirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)))
        root.addView(toastActionRow)

        // Swipe up on toast to dismiss quickly
        var startY = 0f
        root.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { startY = ev.rawY; false }
                MotionEvent.ACTION_MOVE -> {
                    if (ev.rawY - startY < -dp(26)) {
                        root.visibility = View.GONE
                        true
                    } else false
                }
                else -> false
            }
        }

        val params = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels - dp(44)).coerceAtMost(dp(360)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(40)
        }

        runCatching {
            windowManager.addView(root, params)
            topToastRoot = root
        }.onFailure { CrashLogger.record(this, "AddToastOverlay", it) }
    }

    /** Single, ultra-clean draggable 56dp Floating Mic ON / OFF button snapping to screen edges! */
    private fun buildFloatingMicOrb() {
        val dm = resources.displayMetrics
        val containerSize = dp(74)
        val container = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }

        orbPulseRing = View(this).apply {
            visibility = View.GONE
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#38034F46"))
            }
        }
        container.addView(orbPulseRing, FrameLayout.LayoutParams(dp(66), dp(66), Gravity.CENTER))

        orbProgressRing = View(this).apply {
            visibility = View.GONE
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(3), Color.parseColor("#034F46"), dpF(16f), dpF(10f))
            }
        }
        container.addView(orbProgressRing, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))

        orbSpinner = ObjectAnimator.ofFloat(orbProgressRing, View.ROTATION, 0f, 360f).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
        }

        orbBtnView = MicOrbButtonView(this).apply {
            elevation = dpF(8f)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        container.addView(orbBtnView, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))

        val params = WindowManager.LayoutParams(
            containerSize,
            containerSize,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dm.widthPixels - containerSize - dp(8)
            y = (dm.heightPixels * 0.44f).toInt()
        }
        orbParams = params

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false
        var longPressed = false
        val longPressRunnable = Runnable {
            longPressed = true
            container.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showOrbMenuNearOrb()
        }

        container.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    hideOrbMenu()
                    startX = params.x
                    startY = params.y
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    moved = false
                    longPressed = false
                    mainHandler.postDelayed(longPressRunnable, 480L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downRawX).toInt()
                    val dy = (ev.rawY - downRawY).toInt()
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    if (moved) {
                        params.x = (startX + dx).coerceIn(0, dm.widthPixels - containerSize)
                        params.y = (startY + dy).coerceIn(dp(28), dm.heightPixels - containerSize - dp(24))
                        if (container.isAttachedToWindow) runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (!moved && !longPressed && ev.actionMasked == MotionEvent.ACTION_UP) {
                        onMicOrbTapped()
                    } else if (moved) {
                        snapOrbToNearestEdge(container, params, containerSize)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(container, params)
            micOrbRoot = container
        }.onFailure { CrashLogger.record(this, "AddFloatingMicOrb", it) }
    }

    private fun snapOrbToNearestEdge(container: FrameLayout, params: WindowManager.LayoutParams, containerSize: Int) {
        val w = resources.displayMetrics.widthPixels
        val curCenterX = params.x + containerSize / 2
        val targetX = if (curCenterX < w / 2) dp(8) else (w - containerSize - dp(8)).coerceAtLeast(0)
        val startX = params.x
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = OvershootInterpolator(0.75f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                params.x = (startX + (targetX - startX) * f).toInt()
                if (container.isAttachedToWindow) runCatching { windowManager.updateViewLayout(container, params) }
            }
            start()
        }
    }

    private fun buildOrbLongPressMenu() {
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            elevation = dpF(10f)
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FAF8F0"))
                cornerRadius = dpF(24f)
                setStroke(dp(1), Color.parseColor("#332A2825"))
            }
        }
        val appBtn = makeCapsuleBtn("Open App", "#EFEADF", "#2A2825").apply {
            setOnClickListener {
                hideOrbMenu()
                runCatching {
                    startActivity(Intent(this@TopHudOverlayService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
        val exitBtn = makeCapsuleBtn("Exit", "#9C241E", "#FFFFFF").apply {
            setOnClickListener {
                hideOrbMenu()
                SkyDiveApplication.maybeInstance()?.agentController?.stopActiveRun()
                stopSelf()
            }
        }
        menu.addView(appBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        menu.addView(exitBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(24)
            y = dp(120)
        }
        orbMenuParams = params
        runCatching {
            windowManager.addView(menu, params)
            orbMenuRoot = menu
        }
    }

    private fun showOrbMenuNearOrb() {
        val menu = orbMenuRoot ?: return
        val op = orbParams ?: return
        val mp = orbMenuParams ?: return
        val dm = resources.displayMetrics
        mp.y = (op.y + dp(16)).coerceIn(dp(40), dm.heightPixels - dp(90))
        mp.x = if (op.x > dm.widthPixels / 2) (op.x - dp(168)).coerceAtLeast(dp(12)) else (op.x + dp(78)).coerceAtMost(dm.widthPixels - dp(170))
        menu.visibility = View.VISIBLE
        if (menu.isAttachedToWindow) runCatching { windowManager.updateViewLayout(menu, mp) }
        mainHandler.postDelayed({ hideOrbMenu() }, 4200L)
    }

    private fun hideOrbMenu() {
        orbMenuRoot?.visibility = View.GONE
    }

    private fun onMicOrbTapped() {
        val app = SkyDiveApplication.maybeInstance() ?: return
        val st = app.agentController.uiState.value
        val vs = app.agentController.voiceController.state.value

        micOrbRoot?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        when {
            st.isRunning || st.phase in setOf(HudPhase.THINKING, HudPhase.ACTING, HudPhase.WATCHING) -> {
                app.agentController.stopActiveRun()
                pointerLayer?.fadeOutWhenIdle(250L)
            }
            vs.listening || vs.bufferingPause -> {
                // Tap Mic OFF while speaking -> flush spoken words immediately & execute!
                app.agentController.stopVoiceMicAndRun()
            }
            else -> {
                // Tap Mic ON -> start crystal-clear listening!
                app.agentController.startVoiceListening()
            }
        }
    }

    private fun makeCapsuleBtn(label: String, bgHex: String, fgHex: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(12), 0, dp(12), 0)
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dpF(50f)
            }
        }

    private fun observeState() {
        val app = SkyDiveApplication.maybeInstance() ?: return
        scope.launch {
            app.agentController.uiState.collect { st -> render(st) }
        }
        scope.launch {
            app.agentController.voiceController.state.collect { vs ->
                renderOrbAndWhisper(vs, app.agentController.uiState.value)
            }
        }
    }

    private fun renderOrbAndWhisper(
        vs: com.ikykalok.skydive.core.voice.VoiceState,
        st: AgentUiState
    ) {
        val working = st.isRunning || st.phase in setOf(HudPhase.THINKING, HudPhase.ACTING, HudPhase.WATCHING)
        val listeningNow = !working && (vs.listening || vs.bufferingPause)

        orbBtnView.setVisualMode(
            when {
                working -> MicOrbVisual.WORKING
                listeningNow -> MicOrbVisual.LISTENING
                else -> MicOrbVisual.STANDBY
            }
        )

        if (listeningNow) {
            orbPulseRing.visibility = View.VISIBLE
            val s = 1.0f + (vs.rmsLevel.coerceIn(0f, 1f) * 0.28f)
            orbPulseRing.animate().scaleX(s).scaleY(s).setDuration(90L).start()
        } else {
            orbPulseRing.visibility = View.GONE
            orbPulseRing.scaleX = 1f
            orbPulseRing.scaleY = 1f
        }

        if (working) {
            orbProgressRing.visibility = View.VISIBLE
            if (orbSpinner?.isStarted != true) orbSpinner?.start()
        } else {
            orbSpinner?.cancel()
            orbProgressRing.visibility = View.GONE
        }

        if (!working && (vs.listening || vs.transcribing)) {
            autoHideToastRunnable?.let { mainHandler.removeCallbacks(it) }
            val spoken = vs.partialTranscript.trim()
            toastHeaderText.text = when {
                vs.transcribing -> vs.statusNote.ifBlank { "Understanding speech…" }
                spoken.isNotBlank() -> spoken
                else -> "Listening… tap Mic when done"
            }
            toastBodyText.visibility = View.GONE
            toastActionRow.visibility = View.GONE
            if (!isCapturingCleanFrame) topToastRoot?.visibility = View.VISIBLE
        } else if (!working && st.phase == HudPhase.IDLE && st.statusText == "Tap Mic anytime") {
            toastHeaderText.text = "SkyDive ready • Tap the floating Mic button"
            toastBodyText.visibility = View.GONE
            toastActionRow.visibility = View.GONE
            if (!isCapturingCleanFrame) topToastRoot?.visibility = View.VISIBLE
            scheduleToastAutoHide(2600L)
        }
    }

    private fun render(st: AgentUiState) {
        val app = SkyDiveApplication.maybeInstance()
        val vs = app?.agentController?.voiceController?.state?.value
        val settings = app?.agentController?.currentSettings()
        if (vs != null) renderOrbAndWhisper(vs, st)

        val working = st.isRunning || st.phase in setOf(HudPhase.THINKING, HudPhase.ACTING, HudPhase.WATCHING)
        val shouldShowToast = working ||
            st.phase == HudPhase.CONFIRMING ||
            st.phase == HudPhase.DONE ||
            st.phase == HudPhase.ERROR ||
            (vs?.listening == true || vs?.transcribing == true)

        if (!shouldShowToast) {
            if (st.phase == HudPhase.IDLE && st.statusText != "Tap Mic anytime") {
                topToastRoot?.visibility = View.GONE
            }
        } else if (vs?.listening != true && vs?.transcribing != true) {
            autoHideToastRunnable?.let { mainHandler.removeCallbacks(it) }
            toastHeaderText.text = when (st.phase) {
                HudPhase.THINKING -> st.statusText.ifBlank { "Thinking…" }
                HudPhase.ACTING -> st.recentSteps.lastOrNull() ?: st.statusText.ifBlank { "Acting…" }
                HudPhase.WATCHING -> st.statusText.ifBlank { "Watching…" }
                HudPhase.CONFIRMING -> "Confirm (${st.confirmation?.secondsRemaining ?: 0}s)"
                HudPhase.DONE -> st.streamingResponse.lineSequence().firstOrNull()?.take(80) ?: "Done ✓"
                HudPhase.ERROR -> st.errorText?.take(85) ?: "Couldn't complete"
                else -> st.statusText
            }
            val detail = when (st.phase) {
                HudPhase.CONFIRMING -> st.confirmation?.description.orEmpty()
                HudPhase.ERROR -> st.errorText.orEmpty()
                HudPhase.DONE -> st.streamingResponse
                else -> ""
            }
            toastBodyText.text = detail
            toastBodyText.visibility = if (st.phase == HudPhase.CONFIRMING || st.phase == HudPhase.ERROR || toastExpanded) View.VISIBLE else View.GONE
            toastActionRow.visibility = if (st.phase == HudPhase.CONFIRMING) View.VISIBLE else View.GONE
            if (!isCapturingCleanFrame) topToastRoot?.visibility = View.VISIBLE

            if (st.phase == HudPhase.DONE || st.phase == HudPhase.ERROR) {
                scheduleToastAutoHide(3800L)
            }
        }

        pointerLayer?.updateStaticOverlays(
            annotations = st.annotations,
            numberedNodes = if (st.showNumbers) st.numberedNodes else emptyList(),
            gridState = st.gridState
        )
        if (!working && st.annotations.isEmpty() && st.showArrow && settings?.showPointerArrow == true) {
            pointerLayer?.fadeOutWhenIdle(900L)
        }
    }

    private fun scheduleToastAutoHide(delayMs: Long) {
        autoHideToastRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            val st = SkyDiveApplication.maybeInstance()?.agentController?.uiState?.value
            val vs = SkyDiveApplication.maybeInstance()?.agentController?.voiceController?.state?.value
            if (vs?.listening != true && st?.isRunning != true && st?.phase != HudPhase.CONFIRMING) {
                topToastRoot?.visibility = View.GONE
            }
        }
        autoHideToastRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SkyDive Floating Mic", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stopPi = PendingIntent.getService(this, 1, Intent(this, TopHudOverlayService::class.java).apply { action = ACTION_STOP }, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_tile)
            .setContentTitle("SkyDive Mic Ready")
            .setContentText("Tap the floating Mic button anywhere on screen.")
            .setContentIntent(openPi)
            .addAction(0, "Stop", stopPi)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        if (activeInstance === this) activeInstance = null
        mainHandler.removeCallbacksAndMessages(null)
        orbSpinner?.cancel()
        scope.cancel()
        micOrbRoot?.let { if (it.isAttachedToWindow) runCatching { windowManager.removeView(it) } }
        topToastRoot?.let { if (it.isAttachedToWindow) runCatching { windowManager.removeView(it) } }
        orbMenuRoot?.let { if (it.isAttachedToWindow) runCatching { windowManager.removeView(it) } }
        pointerLayer?.let { if (it.isAttachedToWindow) runCatching { windowManager.removeView(it) } }
        super.onDestroy()
    }
}

private enum class MicOrbVisual { STANDBY, LISTENING, WORKING }

/** Crisp vector-drawn 56dp Floating Mic ON/OFF/Stop circle (zero OEM emoji glitches!). */
private class MicOrbButtonView(context: Context) : View(context) {
    private var mode = MicOrbVisual.STANDBY
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arcRect = RectF()
    private val micRect = RectF()
    private val stopRect = RectF()

    fun setVisualMode(next: MicOrbVisual) {
        if (mode == next) return
        mode = next
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = (minOf(width, height) / 2f) - 4f

        when (mode) {
            MicOrbVisual.STANDBY -> {
                bgPaint.color = Color.parseColor("#FAF8F0")
                borderPaint.color = Color.parseColor("#402A2825")
                borderPaint.strokeWidth = r * 0.08f
                fillIconPaint.color = Color.parseColor("#034F46")
                iconPaint.color = Color.parseColor("#034F46")
            }
            MicOrbVisual.LISTENING -> {
                bgPaint.color = Color.parseColor("#034F46")
                borderPaint.color = Color.parseColor("#FAF8F0")
                borderPaint.strokeWidth = r * 0.08f
                fillIconPaint.color = Color.parseColor("#FAF8F0")
                iconPaint.color = Color.parseColor("#FAF8F0")
            }
            MicOrbVisual.WORKING -> {
                bgPaint.color = Color.parseColor("#9C241E")
                borderPaint.color = Color.parseColor("#FAF8F0")
                borderPaint.strokeWidth = r * 0.08f
                fillIconPaint.color = Color.parseColor("#FFFFFF")
            }
        }

        canvas.drawCircle(cx, cy, r, bgPaint)
        canvas.drawCircle(cx, cy, r - borderPaint.strokeWidth * 0.5f, borderPaint)

        if (mode == MicOrbVisual.WORKING) {
            val s = r * 0.34f
            stopRect.set(cx - s, cy - s, cx + s, cy + s)
            canvas.drawRoundRect(stopRect, r * 0.1f, r * 0.1f, fillIconPaint)
            return
        }

        // Crisp vector Microphone glyph
        val mw = r * 0.24f
        val mh = r * 0.42f
        micRect.set(cx - mw, cy - mh * 0.85f, cx + mw, cy + mh * 0.22f)
        canvas.drawRoundRect(micRect, mw, mw, fillIconPaint)

        iconPaint.strokeWidth = r * 0.10f
        val aw = r * 0.42f
        arcRect.set(cx - aw, cy - aw * 0.35f, cx + aw, cy + aw * 0.92f)
        canvas.drawArc(arcRect, 12f, 156f, false, iconPaint)
        canvas.drawLine(cx, arcRect.bottom, cx, cy + r * 0.60f, iconPaint)
        canvas.drawLine(cx - r * 0.22f, cy + r * 0.60f, cx + r * 0.22f, cy + r * 0.60f, iconPaint)
    }
}

/**
 * 120fps Hardware-Accelerated Pointer Layer (`SkyDive v1.0.5`).
 * Container (`setWillNotDraw(true)`) NEVER invalidates or redraws full-screen pixels!
 * `arrowView` is GPU texture-cached (`LAYER_TYPE_HARDWARE`) and moves exclusively via
 * AndroidX `SpringAnimation` (`TRANSLATION_X`, `TRANSLATION_Y`).
 */
private class SkyDivePointerLayer(context: Context) : FrameLayout(context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val staticAnnotationsView = StaticAnnotationsView(context)
    private val arrowView: ImageView
    private val rippleView: View
    private val labelPill: TextView

    private val springX: SpringAnimation
    private val springY: SpringAnimation
    private val tipOffsetX: Float
    private val tipOffsetY: Float
    private val arrowSizePx: Int
    private val rippleSizePx: Int
    private var idleFadeRunnable: Runnable? = null

    init {
        setWillNotDraw(true)
        addView(staticAnnotationsView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val dm = resources.displayMetrics
        val d2px = { dp: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, dm) }
        arrowSizePx = d2px(40f).toInt()
        rippleSizePx = d2px(56f).toInt()
        tipOffsetX = d2px(4f)
        tipOffsetY = d2px(4f)

        rippleView = View(context).apply {
            alpha = 0f
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#22034F46"))
                setStroke(d2px(3f).toInt(), Color.parseColor("#034F46"))
            }
        }
        addView(rippleView, LayoutParams(rippleSizePx, rippleSizePx))

        labelPill = TextView(context).apply {
            alpha = 0f
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            textSize = 11.5f
            setTextColor(Color.parseColor("#2A2825"))
            setPadding(d2px(10f).toInt(), d2px(4f).toInt(), d2px(10f).toInt(), d2px(4f).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5FAF8F0"))
                cornerRadius = d2px(16f)
                setStroke(d2px(1.2f).toInt(), Color.parseColor("#034F46"))
            }
        }
        addView(labelPill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        arrowView = ImageView(context).apply {
            alpha = 0f
            setImageBitmap(renderCursorBitmapOnce(arrowSizePx, tipOffsetX, tipOffsetY))
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            translationX = dm.widthPixels * 0.82f
            translationY = dm.heightPixels * 0.72f
        }
        addView(arrowView, LayoutParams(arrowSizePx, arrowSizePx))

        springX = SpringAnimation(arrowView, DynamicAnimation.TRANSLATION_X).apply {
            spring = SpringForce().apply {
                stiffness = SpringForce.STIFFNESS_MEDIUM
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
            }
        }
        springY = SpringAnimation(arrowView, DynamicAnimation.TRANSLATION_Y).apply {
            spring = SpringForce().apply {
                stiffness = SpringForce.STIFFNESS_MEDIUM
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
            }
        }
    }

    private fun renderCursorBitmapOnce(size: Int, ox: Float, oy: Float): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val w = size - ox - 4f
        val path = Path().apply {
            moveTo(ox, oy)
            lineTo(ox + w * 0.88f, oy + w * 0.36f)
            lineTo(ox + w * 0.48f, oy + w * 0.54f)
            lineTo(ox + w * 0.30f, oy + w * 0.94f)
            close()
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FAF8F0")
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
            strokeJoin = Paint.Join.ROUND
        }
        c.drawPath(path, fill)
        c.drawPath(path, stroke)
        return bmp
    }

    fun animateGlideTo(tx: Float, ty: Float, label: String, tapRipple: Boolean, durationMs: Long = 190L) {
        idleFadeRunnable?.let { mainHandler.removeCallbacks(it) }
        val stiffness = if (durationMs <= 170L) 1800f else SpringForce.STIFFNESS_MEDIUM
        springX.spring.stiffness = stiffness
        springY.spring.stiffness = stiffness

        arrowView.animate().cancel()
        arrowView.alpha = 1f
        val targetX = (tx - tipOffsetX).coerceIn(0f, (width - 12).coerceAtLeast(100).toFloat())
        val targetY = (ty - tipOffsetY).coerceIn(0f, (height - 12).coerceAtLeast(100).toFloat())
        springX.animateToFinalPosition(targetX)
        springY.animateToFinalPosition(targetY)

        if (tapRipple) {
            arrowView.scaleX = 1f
            arrowView.scaleY = 1f
            arrowView.animate()
                .scaleX(0.84f).scaleY(0.84f)
                .setDuration(110L)
                .withEndAction {
                    arrowView.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                }.start()

            rippleView.animate().cancel()
            rippleView.translationX = tx - rippleSizePx / 2f
            rippleView.translationY = ty - rippleSizePx / 2f
            rippleView.scaleX = 0.35f
            rippleView.scaleY = 0.35f
            rippleView.alpha = 0.9f
            rippleView.animate()
                .scaleX(1.38f).scaleY(1.38f).alpha(0f)
                .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
                .setDuration(260L)
                .start()
        }

        showMicroLabel(tx, ty, label)
        fadeOutWhenIdle(1250L)
    }

    fun animateSwipe(x1: Float, y1: Float, x2: Float, y2: Float, label: String, durationMs: Long = 240L) {
        idleFadeRunnable?.let { mainHandler.removeCallbacks(it) }
        springX.cancel(); springY.cancel()
        arrowView.alpha = 1f
        arrowView.translationX = x1 - tipOffsetX
        arrowView.translationY = y1 - tipOffsetY
        arrowView.animate()
            .translationX(x2 - tipOffsetX)
            .translationY(y2 - tipOffsetY)
            .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
            .setDuration(durationMs.coerceIn(140L, 420L))
            .start()
        showMicroLabel(x2, y2, label)
        fadeOutWhenIdle(1100L)
    }

    private fun showMicroLabel(tx: Float, ty: Float, label: String) {
        labelPill.animate().cancel()
        if (label.isBlank()) {
            labelPill.alpha = 0f
            return
        }
        val dm = resources.displayMetrics
        labelPill.text = label.take(22)
        val px = (tx + arrowSizePx * 0.65f).coerceIn(16f, (dm.widthPixels - arrowSizePx * 4).coerceAtLeast(120).toFloat())
        val py = (ty + arrowSizePx * 0.55f).coerceIn(96f, (dm.heightPixels - 120).coerceAtLeast(200).toFloat())
        labelPill.translationX = px
        labelPill.translationY = py
        labelPill.alpha = 1f
    }

    fun fadeOutWhenIdle(delayMs: Long) {
        idleFadeRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            arrowView.animate().alpha(0f).setDuration(240L).start()
            labelPill.animate().alpha(0f).setDuration(200L).start()
        }
        idleFadeRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    fun updateStaticOverlays(
        annotations: List<GuideAnnotation>,
        numberedNodes: List<UiElementNode>,
        gridState: GridState
    ) {
        staticAnnotationsView.update(annotations, numberedNodes, gridState)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacksAndMessages(null)
        springX.cancel()
        springY.cancel()
        super.onDetachedFromWindow()
    }
}

/** Static overlay canvas that ONLY redraws when Guide annotations / #N labels / Aim Grid actually change. */
private class StaticAnnotationsView(context: Context) : View(context) {
    private var annotations: List<GuideAnnotation> = emptyList()
    private var numberedNodes: List<UiElementNode> = emptyList()
    private var gridState: GridState = GridState()

    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.FILL }
    private val badgeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); textSize = 30f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val gridBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC034F46"); style = Paint.Style.STROKE; strokeWidth = 3.5f }
    private val gridFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22FAF8F0"); style = Paint.Style.FILL }
    private val gridNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); textSize = 42f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); style = Paint.Style.FILL }
    private val pillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val guideStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.STROKE; strokeWidth = 7f }
    private val guideOuterStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); style = Paint.Style.STROKE; strokeWidth = 11f }
    private val guideFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2E034F46"); style = Paint.Style.FILL }

    fun update(annotations: List<GuideAnnotation>, numberedNodes: List<UiElementNode>, gridState: GridState) {
        if (this.annotations == annotations && this.numberedNodes == numberedNodes && this.gridState == gridState) return
        this.annotations = annotations
        this.numberedNodes = numberedNodes
        this.gridState = gridState
        val visible = gridState.active || annotations.isNotEmpty() || numberedNodes.isNotEmpty()
        visibility = if (visible) VISIBLE else GONE
        if (visible) postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (gridState.active) {
            for (cell in gridState.cells) {
                val l = (cell.left / 1000f) * width
                val t = (cell.top / 1000f) * height
                val r = ((cell.left + cell.size) / 1000f) * width
                val b = ((cell.top + cell.size) / 1000f) * height
                canvas.drawRect(l, t, r, b, gridFill)
                canvas.drawRect(l, t, r, b, gridBorder)
                val cx = (l + r) / 2f; val cy = (t + b) / 2f
                canvas.drawCircle(cx, cy, 28f, pillBg)
                canvas.drawCircle(cx, cy, 28f, pillBorder)
                canvas.drawText(cell.number.toString(), cx, cy + 14f, gridNumPaint)
            }
        }
        for (a in annotations) {
            when (a.kind) {
                "circle", "point" -> {
                    canvas.drawCircle(a.x1, a.y1, a.radius, guideFill)
                    canvas.drawCircle(a.x1, a.y1, a.radius, guideOuterStroke)
                    canvas.drawCircle(a.x1, a.y1, a.radius, guideStroke)
                }
                "highlight" -> {
                    canvas.drawRect(a.x1, a.y1, a.x2, a.y2, guideFill)
                    canvas.drawRect(a.x1, a.y1, a.x2, a.y2, guideOuterStroke)
                    canvas.drawRect(a.x1, a.y1, a.x2, a.y2, guideStroke)
                }
                "arrow" -> {
                    canvas.drawLine(a.x1, a.y1, a.x2, a.y2, guideOuterStroke)
                    canvas.drawLine(a.x1, a.y1, a.x2, a.y2, guideStroke)
                    canvas.drawCircle(a.x2, a.y2, 14f, badgeBg)
                }
            }
        }
        for (n in numberedNodes.take(48)) {
            val bx = (n.bounds.left + 20f).coerceIn(28f, width - 28f)
            val by = (n.bounds.top + 20f).coerceIn(110f, height - 28f)
            canvas.drawCircle(bx, by, 22f, badgeBg)
            canvas.drawCircle(bx, by, 22f, badgeStroke)
            canvas.drawText(n.id.toString(), bx, by + 10f, badgeText)
        }
    }
}
