package com.ikykalok.skydive.platform.overlay

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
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
import kotlin.math.sin

/**
 * SkyDive v1.0.3 Ultra-Clean Floating Pill HUD + Real Full-Screen Gliding Mouse-Like Arrow:
 * - Zero mode clutter or extra drawers in the top bar (all 4 modes live in HomeScreen!).
 * - Sleek single capsule: [ ● |||||  Status / Live Words   (🎤) (■) ]
 * - Dedicated full-screen (MATCH_PARENT x MATCH_PARENT) click-through Pointer Canvas with
 *   smooth Quadratic Bézier human-like cursor gliding, scale bounce, teal tap ripple,
 *   swipe motion trail, resting breath animation, and capture self-exclusion!
 * - Zero Compose-in-Service crashes (`specialUse` foreground service).
 */
class TopHudOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var hudContainer: LinearLayout? = null
    private var pointerView: SkyDivePointerView? = null

    private lateinit var waveformView: MiniWaveformView
    private lateinit var titleText: TextView
    private lateinit var responseCardText: TextView
    private lateinit var actionRow: LinearLayout
    private lateinit var micBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var cancelConfirmBtn: Button
    private lateinit var nowConfirmBtn: Button
    private var responseExpanded = false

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

        /** Glides the full-screen floating arrow cursor smoothly along a curved human path to (x, y). */
        fun animatePointerTap(x: Float, y: Float, label: String, durationMs: Long = 320L) {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.pointerView?.animateGlideTo(x, y, label, tapRipple = true, durationMs = durationMs)
            }
        }

        /** Glides the arrow to (x1, y1) and visibly sweeps across to (x2, y2). */
        fun animatePointerSwipe(x1: Float, y1: Float, x2: Float, y2: Float, label: String, durationMs: Long = 360L) {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                svc.pointerView?.animateSwipe(x1, y1, x2, y2, label, durationMs = durationMs)
            }
        }

        /** Gently returns the arrow to its corner rest spot when idle. */
        fun parkPointerIdle() {
            val svc = activeInstance ?: return
            svc.mainHandler.post { svc.pointerView?.parkIdle() }
        }

        /** Self-exclusion: hides HUD pill & floating arrow briefly during MediaProjection frame grab. */
        fun setCleanCaptureHidden(hidden: Boolean) {
            isCapturingCleanFrame = hidden
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                val vis = if (hidden) View.INVISIBLE else View.VISIBLE
                svc.hudContainer?.visibility = vis
                svc.pointerView?.visibility = vis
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
        buildMinimalTopPill()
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

    private fun buildPointerLayer() {
        val view = SkyDivePointerView(this)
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
            windowManager.addView(view, params)
            pointerView = view
        }.onFailure { CrashLogger.record(this, "AddPointerLayer", it) }
    }

    private fun buildMinimalTopPill() {
        val app = SkyDiveApplication.maybeInstance()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FAF8F0")) // DESIGN.md crisp elevated paper
                cornerRadius = dp(26).toFloat()
                setStroke(dp(1), Color.parseColor("#2A282524"))
            }
        }

        // Single clean horizontal capsule: [ Waveform/Dot | Live status/words | (Mic) (Stop) ]
        val pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        waveformView = MiniWaveformView(this)
        pillRow.addView(waveformView, LinearLayout.LayoutParams(dp(26), dp(22)).apply { marginEnd = dp(8) })

        titleText = TextView(this).apply {
            text = "SkyDive • Ready"
            setTextColor(Color.parseColor("#2A2825"))
            textSize = 13f
            maxLines = 2
            setOnClickListener {
                if (responseCardText.text.isNotBlank()) {
                    responseExpanded = !responseExpanded
                    responseCardText.visibility = if (responseExpanded) View.VISIBLE else View.GONE
                }
            }
        }
        pillRow.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })

        micBtn = makeCircleIconBtn("🎤", "#EFEADF", "#034F46").apply {
            setOnClickListener { app?.agentController?.toggleHandsFreeMute() }
        }
        pillRow.addView(micBtn, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(6) })

        stopBtn = makeCircleIconBtn("■", "#9C241E", "#FFFFFF").apply {
            setOnClickListener {
                app?.agentController?.stopActiveRun()
                stopSelf()
            }
        }
        pillRow.addView(stopBtn, LinearLayout.LayoutParams(dp(34), dp(34)))

        root.addView(pillRow)

        responseCardText = TextView(this).apply {
            setTextColor(Color.parseColor("#2A2825"))
            textSize = 12.5f
            setPadding(dp(4), dp(6), dp(4), dp(2))
            visibility = View.GONE
            maxLines = 6
        }
        root.addView(responseCardText)

        // Safety confirmation bar — visible ONLY when confirming a risky step!
        actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(7), 0, 0)
            visibility = View.GONE
        }
        cancelConfirmBtn = makeCapsuleBtn("Cancel", "#EFEADF", "#2A2825").apply {
            setOnClickListener { app?.agentController?.confirmPending(false) }
        }
        nowConfirmBtn = makeCapsuleBtn("Allow", "#034F46", "#FFFFFF").apply {
            setOnClickListener { app?.agentController?.confirmPending(true) }
        }
        actionRow.addView(cancelConfirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(8) })
        actionRow.addView(nowConfirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)))
        root.addView(actionRow)

        val params = WindowManager.LayoutParams(
            resources.displayMetrics.widthPixels - dp(28),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(36)
        }

        // Smooth drag-to-reposition
        var startY = 0
        var touchStartY = 0f
        root.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { startY = params.y; touchStartY = ev.rawY; false }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (ev.rawY - touchStartY).toInt()
                    if (kotlin.math.abs(dy) > 12) {
                        params.y = (startY + dy).coerceIn(dp(24), resources.displayMetrics.heightPixels - dp(180))
                        if (root.isAttachedToWindow) runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    false
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(root, params)
            hudContainer = root
        }.onFailure { CrashLogger.record(this, "AddHudView", it) }
    }

    private fun makeCircleIconBtn(label: String, bgHex: String, fgHex: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.parseColor(fgHex))
            setPadding(0, 0, 0, 0)
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(bgHex))
            }
        }

    private fun makeCapsuleBtn(label: String, bgHex: String, fgHex: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 11.5f
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(12), 0, dp(12), 0)
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(50).toFloat()
            }
        }

    private fun observeState() {
        val app = SkyDiveApplication.maybeInstance() ?: return
        scope.launch {
            app.agentController.uiState.collect { st -> render(st) }
        }
        scope.launch {
            app.agentController.voiceController.state.collect { vs ->
                waveformView.setAudio(vs.listening, vs.rmsLevel)
                if (vs.listening) {
                    val base = if (vs.partialTranscript.isNotBlank()) vs.partialTranscript else "Listening… speak naturally"
                    titleText.text = if (vs.bufferingPause) "$base (pause = run)" else base
                } else if (vs.transcribing) {
                    titleText.text = vs.statusNote.ifBlank { "Understanding speech…" }
                }
            }
        }
    }

    private fun render(st: AgentUiState) {
        val settings = SkyDiveApplication.maybeInstance()?.agentController?.currentSettings()
        val micMuted = st.micMuted
        waveformView.setPhase(st.phase)

        (micBtn.background as? GradientDrawable)?.setColor(
            Color.parseColor(if (micMuted) "#EFEADF" else "#034F46")
        )
        micBtn.setTextColor(Color.parseColor(if (micMuted) "#6B6458" else "#FFFFFF"))
        micBtn.text = if (micMuted) "🔇" else "🎤"

        val voiceListening = SkyDiveApplication.maybeInstance()?.agentController?.voiceController?.state?.value?.listening == true
        if (!voiceListening) {
            titleText.text = when (st.phase) {
                HudPhase.IDLE -> "SkyDive (${st.activeMode.title})${if (st.liveMode) " • Live" else ""}"
                HudPhase.LISTENING -> "Listening…"
                HudPhase.THINKING -> st.statusText.ifBlank { "Thinking…" }
                HudPhase.ACTING -> st.recentSteps.lastOrNull() ?: st.statusText.ifBlank { "Working…" }
                HudPhase.WATCHING -> st.statusText.ifBlank { "Watching…" }
                HudPhase.CONFIRMING -> "Confirm (${st.confirmation?.secondsRemaining ?: 0}s)"
                HudPhase.DONE -> st.streamingResponse.lineSequence().firstOrNull()?.take(75) ?: "Done ✓"
                HudPhase.ERROR -> st.errorText?.take(80) ?: "Couldn't complete that"
            }
        }

        val longText = when {
            st.phase == HudPhase.CONFIRMING -> st.confirmation?.description.orEmpty()
            st.phase == HudPhase.ERROR -> st.errorText.orEmpty()
            st.streamingResponse.isNotBlank() -> st.streamingResponse
            else -> ""
        }
        responseCardText.text = longText
        if (st.phase == HudPhase.CONFIRMING || st.phase == HudPhase.ERROR || (st.phase == HudPhase.DONE && longText.isNotBlank())) {
            responseCardText.visibility = View.VISIBLE
        } else if (!responseExpanded) {
            responseCardText.visibility = View.GONE
        }
        actionRow.visibility = if (st.phase == HudPhase.CONFIRMING) View.VISIBLE else View.GONE

        pointerView?.updateOverlays(
            showArrow = st.showArrow && settings?.showPointerArrow != false,
            annotations = st.annotations,
            numberedNodes = if (st.showNumbers) st.numberedNodes else emptyList(),
            gridState = st.gridState
        )
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SkyDive Assistant HUD", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stopPi = PendingIntent.getService(this, 1, Intent(this, TopHudOverlayService::class.java).apply { action = ACTION_STOP }, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_tile)
            .setContentTitle("SkyDive Active")
            .setContentText("Hands-free voice & floating arrow ready. Tap Stop to close.")
            .setContentIntent(openPi)
            .addAction(0, "Stop", stopPi)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        if (activeInstance === this) activeInstance = null
        scope.cancel()
        hudContainer?.let { if (it.isAttachedToWindow) runCatching { windowManager.removeView(it) } }
        pointerView?.let { if (it.isAttachedToWindow) runCatching { windowManager.removeView(it) } }
        super.onDestroy()
    }
}

/** Compact 5-bar waveform / status indicator drawn cleanly in Deep Forest Teal (#034F46). */
private class MiniWaveformView(context: Context) : View(context) {
    private var listening = false
    private var rms = 0.3f
    private var phase = HudPhase.IDLE
    private var tick = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.FILL }
    private val anim = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            tick = it.animatedValue as Float
            invalidate()
        }
    }

    fun setAudio(listening: Boolean, rmsLevel: Float) {
        this.listening = listening
        this.rms = rmsLevel.coerceIn(0.15f, 1f)
        if (listening || phase in setOf(HudPhase.THINKING, HudPhase.ACTING, HudPhase.WATCHING)) {
            if (!anim.isStarted) anim.start()
        }
        invalidate()
    }

    fun setPhase(p: HudPhase) {
        phase = p
        if (listening || p in setOf(HudPhase.THINKING, HudPhase.ACTING, HudPhase.WATCHING)) {
            if (!anim.isStarted) anim.start()
        } else {
            anim.cancel()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = Color.parseColor(
            when (phase) {
                HudPhase.ERROR -> "#9C241E"
                HudPhase.THINKING, HudPhase.CONFIRMING -> "#F0AE39"
                HudPhase.WATCHING -> "#5E224A"
                else -> "#034F46"
            }
        )
        if (!listening && phase !in setOf(HudPhase.THINKING, HudPhase.ACTING, HudPhase.WATCHING)) {
            canvas.drawCircle(width / 2f, height / 2f, minOf(width, height) * 0.24f, paint)
            return
        }
        val ratios = floatArrayOf(0.55f, 0.85f, 1f, 0.85f, 0.55f)
        val barW = width / 9f
        val gap = barW * 0.7f
        val startX = (width - (ratios.size * barW + (ratios.size - 1) * gap)) / 2f
        val cy = height / 2f
        ratios.forEachIndexed { idx, r ->
            val wave = ((sin(tick - idx * 0.8f) + 1f) / 2f)
            val amp = if (listening) (0.35f + 0.65f * rms) else 0.7f
            val h = maxOf(barW, height * 0.85f * r * (0.3f + 0.7f * wave) * amp)
            val x = startX + idx * (barW + gap)
            canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, paint)
        }
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Full-Screen Click-Through Pointer & Annotation Layer (`MATCH_PARENT x MATCH_PARENT`).
 * Smoothly glides the cursor arrow along Quadratic Bézier curves across any app on screen!
 */
private class SkyDivePointerView(context: Context) : View(context) {
    private var showArrow = false
    private var pointerX = 820f
    private var pointerY = 1650f
    private var pointerScale = 1f
    private var pointerLabel = ""
    private var rippleRadius = 0f
    private var rippleAlpha = 0
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeTrailAlpha = 0
    private var activeGlide: ValueAnimator? = null
    private var initializedPos = false

    private var annotations: List<GuideAnnotation> = emptyList()
    private var numberedNodes: List<UiElementNode> = emptyList()
    private var gridState: GridState = GridState()

    private val arrowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.FILL }
    private val arrowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FAF8F0")
        style = Paint.Style.STROKE
        strokeWidth = 6f
        setShadowLayer(10f, 0f, 4f, Color.parseColor("#772A2825"))
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.STROKE; strokeWidth = 6f }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B6B5E"); style = Paint.Style.STROKE; strokeWidth = 9f; strokeCap = Paint.Cap.ROUND }
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.FILL }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); textSize = 30f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val gridBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC034F46"); style = Paint.Style.STROKE; strokeWidth = 3.5f }
    private val gridFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22FAF8F0"); style = Paint.Style.FILL }
    private val gridNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); textSize = 42f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); style = Paint.Style.FILL; setShadowLayer(8f, 0f, 3f, Color.parseColor("#552A2825")) }
    private val pillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A2825"); textSize = 28f; isFakeBoldText = true }
    private val guideStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.STROKE; strokeWidth = 7f }
    private val guideOuterStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); style = Paint.Style.STROKE; strokeWidth = 11f }
    private val guideFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2E034F46"); style = Paint.Style.FILL }
    private val arrowPath = Path()
    private val glideInterpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!initializedPos && w > 0 && h > 0) {
            pointerX = w * 0.84f
            pointerY = h * 0.78f
            initializedPos = true
        }
    }

    fun updateOverlays(
        showArrow: Boolean,
        annotations: List<GuideAnnotation>,
        numberedNodes: List<UiElementNode>,
        gridState: GridState
    ) {
        this.showArrow = showArrow
        this.annotations = annotations
        this.numberedNodes = numberedNodes
        this.gridState = gridState
        postInvalidateOnAnimation()
    }

    fun parkIdle() {
        val w = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        animateGlideTo(w * 0.84f, h * 0.78f, "", tapRipple = false, durationMs = 420L)
    }

    /** Curved Quadratic Bézier human-like cursor glide + scale press bounce + expanding ripple! */
    fun animateGlideTo(tx: Float, ty: Float, label: String, tapRipple: Boolean, durationMs: Long = 320L) {
        showArrow = true
        pointerLabel = label
        val sx = pointerX
        val sy = pointerY
        // Subtle human arc control point perpendicular to straight line
        val cx = (sx + tx) / 2f + ((sy - ty) * 0.14f).coerceIn(-90f, 90f)
        val cy = (sy + ty) / 2f + ((tx - sx) * 0.10f).coerceIn(-90f, 90f)

        activeGlide?.cancel()
        activeGlide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.coerceIn(180L, 650L)
            interpolator = glideInterpolator
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val inv = 1f - t
                pointerX = inv * inv * sx + 2f * inv * t * cx + t * t * tx
                pointerY = inv * inv * sy + 2f * inv * t * cy + t * t * ty
                pointerScale = if (tapRipple && t > 0.75f) 0.86f + 0.14f * ((t - 0.75f) / 0.25f) else 1f
                postInvalidateOnAnimation()
            }
            start()
        }
        if (tapRipple) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = (durationMs * 0.72f).toLong()
                duration = 380L
                interpolator = OvershootInterpolator(0.8f)
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    rippleRadius = 14f + 60f * f
                    rippleAlpha = ((1f - f) * 215f).toInt().coerceIn(0, 215)
                    postInvalidateOnAnimation()
                }
                start()
            }
        }
    }

    fun animateSwipe(x1: Float, y1: Float, x2: Float, y2: Float, label: String, durationMs: Long = 360L) {
        showArrow = true
        pointerLabel = label
        swipeStartX = x1; swipeStartY = y1; swipeTrailAlpha = 210
        activeGlide?.cancel()
        activeGlide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.coerceIn(200L, 650L)
            interpolator = glideInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                pointerX = x1 + (x2 - x1) * f
                pointerY = y1 + (y2 - y1) * f
                swipeTrailAlpha = ((1f - f * 0.85f) * 210f).toInt().coerceIn(0, 210)
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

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
            canvas.drawCircle(bx, by, 22f, arrowStroke.apply { strokeWidth = 3f })
            canvas.drawText(n.id.toString(), bx, by + 10f, badgeText)
        }
        arrowStroke.strokeWidth = 6f

        if (!showArrow) return

        if (swipeTrailAlpha > 5) {
            trailPaint.alpha = swipeTrailAlpha
            canvas.drawLine(swipeStartX, swipeStartY, pointerX, pointerY, trailPaint)
        }
        if (rippleAlpha > 5) {
            ripplePaint.alpha = rippleAlpha
            canvas.drawCircle(pointerX, pointerY, rippleRadius, ripplePaint)
        }

        // Gliding Mouse-Like Navigation Arrow Cursor (tip sits cleanly at pointerX, pointerY!)
        canvas.save()
        canvas.scale(pointerScale, pointerScale, pointerX, pointerY)
        arrowPath.reset()
        arrowPath.moveTo(pointerX, pointerY)
        arrowPath.lineTo(pointerX + 48f, pointerY + 20f)
        arrowPath.lineTo(pointerX + 26f, pointerY + 30f)
        arrowPath.lineTo(pointerX + 16f, pointerY + 54f)
        arrowPath.close()
        canvas.drawPath(arrowPath, arrowFill)
        canvas.drawPath(arrowPath, arrowStroke)
        canvas.restore()

        if (pointerLabel.isNotBlank()) {
            val tw = pillText.measureText(pointerLabel)
            val px = (pointerX + 38f).coerceIn(18f, width - tw - 48f)
            val py = (pointerY + 48f).coerceIn(120f, height - 64f)
            canvas.drawRoundRect(px - 14f, py - 28f, px + tw + 14f, py + 12f, 24f, 24f, pillBg)
            canvas.drawRoundRect(px - 14f, py - 28f, px + tw + 14f, py + 12f, 24f, 24f, pillBorder)
            canvas.drawText(pointerLabel, px, py, pillText)
        }
    }
}
