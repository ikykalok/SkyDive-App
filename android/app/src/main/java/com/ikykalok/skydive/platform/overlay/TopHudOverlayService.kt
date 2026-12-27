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
import android.os.IBinder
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
import com.ikykalok.skydive.core.config.CapsuleSize
import com.ikykalok.skydive.core.config.ExecutionMode
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.platform.accessibility.UiElementNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 100% Native Android View Top Floating Capsule HUD + Skywing Companion Badge +
 * Animated Navigation Arrow + 1-48 Numbered Controls + 3x3 Recursive Aiming Grid.
 * Zero Compose-in-Service crashes! Runs cleanly as FOREGROUND_SERVICE_TYPE_SPECIAL_USE.
 */
class TopHudOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var hudContainer: LinearLayout? = null
    private var overlayCanvas: SkyDiveOverlayCanvas? = null

    private lateinit var skywingView: SkywingBadgeView
    private lateinit var dotView: View
    private lateinit var titleText: TextView
    private lateinit var timerText: TextView
    private lateinit var responseText: TextView
    private lateinit var modeChipRow: LinearLayout
    private val modeChips = mutableMapOf<ExecutionMode, Button>()
    private lateinit var historyToggle: TextView
    private lateinit var historyText: TextView
    private lateinit var actionRow: LinearLayout
    private lateinit var micBtn: Button
    private lateinit var numbersBtn: Button
    private lateinit var gridBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var closeBtn: Button
    private lateinit var cancelConfirmBtn: Button
    private lateinit var nowConfirmBtn: Button
    private var historyExpanded = false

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

        fun animatePointerTap(x: Float, y: Float, label: String) {
            activeInstance?.let { svc ->
                svc.scope.launch { svc.overlayCanvas?.animateTo(x, y, label, tapRipple = true) }
            }
        }

        fun animatePointerSwipe(x1: Float, y1: Float, x2: Float, y2: Float, label: String) {
            activeInstance?.let { svc ->
                svc.scope.launch { svc.overlayCanvas?.animateSwipe(x1, y1, x2, y2, label) }
            }
        }

        /** Self-exclusion: temporarily hides HUD & Arrow during frame capture. */
        fun setCleanCaptureHidden(hidden: Boolean) {
            isCapturingCleanFrame = hidden
            activeInstance?.let { svc ->
                svc.scope.launch {
                    val alpha = if (hidden) 0f else 1f
                    svc.hudContainer?.alpha = alpha
                    svc.overlayCanvas?.alpha = alpha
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
        buildOverlayCanvas()
        buildTopHud()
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

    private fun buildOverlayCanvas() {
        val canvas = SkyDiveOverlayCanvas(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        runCatching {
            windowManager.addView(canvas, params)
            overlayCanvas = canvas
        }.onFailure { CrashLogger.record(this, "AddOverlayCanvas", it) }
    }

    private fun buildTopHud() {
        val app = SkyDiveApplication.maybeInstance()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FAF8F0"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#2A282524"))
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        skywingView = SkywingBadgeView(this)
        headerRow.addView(skywingView, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(6) })

        dotView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#034F46"))
            }
        }
        headerRow.addView(dotView, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) })

        titleText = TextView(this).apply {
            text = "SkyDive • Ready"
            setTextColor(Color.parseColor("#2A2825"))
            textSize = 12.5f
            maxLines = 1
        }
        headerRow.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        timerText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#6B6458"))
            textSize = 10.5f
            visibility = View.GONE
        }
        headerRow.addView(timerText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5) })

        numbersBtn = makeCapsuleButton("#", "#EFEADF", "#2A2825").apply {
            setOnClickListener { app?.agentController?.toggleNumberedControls() }
        }
        headerRow.addView(numbersBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })

        gridBtn = makeCapsuleButton("⊞", "#EFEADF", "#2A2825").apply {
            setOnClickListener { app?.agentController?.toggleGrid() }
        }
        headerRow.addView(gridBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })

        micBtn = makeCapsuleButton("Mic", "#034F46", "#FFFFFF").apply {
            setOnClickListener { app?.agentController?.startVoiceListening() }
        }
        headerRow.addView(micBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })

        stopBtn = makeCapsuleButton("Stop", "#9C241E", "#FFFFFF").apply {
            visibility = View.GONE
            setOnClickListener { app?.agentController?.stopActiveRun() }
        }
        headerRow.addView(stopBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })

        closeBtn = makeCapsuleButton("×", "#EFEADF", "#6B6458").apply {
            setOnClickListener {
                app?.agentController?.stopActiveRun()
                stopSelf()
            }
        }
        headerRow.addView(closeBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)))

        root.addView(headerRow)

        // 1-Tap 4-Mode Switcher directly inside the floating capsule (zero Settings detour!)
        modeChipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        ExecutionMode.primaryModes.forEachIndexed { idx, mode ->
            val btn = makeCapsuleButton(mode.title, "#EFEADF", "#2A2825").apply {
                textSize = 10.5f
                setPadding(dp(8), 0, dp(8), 0)
                setOnClickListener { app?.agentController?.setMode(mode) }
            }
            modeChips[mode] = btn
            modeChipRow.addView(btn, LinearLayout.LayoutParams(0, dp(25), 1f).apply {
                if (idx < ExecutionMode.primaryModes.lastIndex) marginEnd = dp(4)
            })
        }
        root.addView(modeChipRow)

        responseText = TextView(this).apply {
            setTextColor(Color.parseColor("#2A2825"))
            textSize = 12f
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
            maxLines = 5
        }
        root.addView(responseText)

        historyToggle = TextView(this).apply {
            setTextColor(Color.parseColor("#034F46"))
            textSize = 11f
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
            setOnClickListener {
                historyExpanded = !historyExpanded
                historyText.visibility = if (historyExpanded) View.VISIBLE else View.GONE
                text = if (historyExpanded) "Hide steps ▲" else "Show steps ▼"
            }
        }
        root.addView(historyToggle)

        historyText = TextView(this).apply {
            setTextColor(Color.parseColor("#6B6458"))
            textSize = 11f
            setPadding(dp(4), dp(3), dp(4), dp(2))
            visibility = View.GONE
        }
        root.addView(historyText)

        actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(7), 0, 0)
            visibility = View.GONE
        }
        cancelConfirmBtn = makeCapsuleButton("Cancel", "#EFEADF", "#2A2825").apply {
            setOnClickListener { app?.agentController?.confirmPending(false) }
        }
        nowConfirmBtn = makeCapsuleButton("Allow", "#034F46", "#FFFFFF").apply {
            setOnClickListener { app?.agentController?.confirmPending(true) }
        }
        actionRow.addView(cancelConfirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(8) })
        actionRow.addView(nowConfirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)))
        root.addView(actionRow)

        val params = WindowManager.LayoutParams(
            resources.displayMetrics.widthPixels - dp(20),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(34)
        }

        // Smooth drag-to-reposition on the Top HUD pill
        var startY = 0
        var touchStartY = 0f
        root.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { startY = params.y; touchStartY = ev.rawY; false }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (ev.rawY - touchStartY).toInt()
                    if (kotlin.math.abs(dy) > 10) {
                        params.y = (startY + dy).coerceIn(dp(24), resources.displayMetrics.heightPixels - dp(200))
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

    private fun makeCapsuleButton(label: String, bgHex: String, fgHex: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 11f
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(9), 0, dp(9), 0)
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
                if (vs.listening && vs.partialTranscript.isNotBlank()) {
                    responseText.text = vs.partialTranscript
                    responseText.visibility = View.VISIBLE
                } else if (vs.transcribing) {
                    responseText.text = "Transcribing audio…"
                    responseText.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun render(st: AgentUiState) {
        val settings = SkyDiveApplication.maybeInstance()?.agentController?.currentSettings()
        val showWing = settings?.showSkywingCompanion != false
        skywingView.visibility = if (showWing) View.VISIBLE else View.GONE
        skywingView.setPhase(st.phase)

        val compact = settings?.hudCapsuleSize == CapsuleSize.COMPACT
        modeChipRow.visibility = if (compact && st.phase == HudPhase.IDLE) View.GONE else View.VISIBLE
        gridBtn.visibility = if (settings?.showGridShortcut != false) View.VISIBLE else View.GONE

        val dotColor = when (st.phase) {
            HudPhase.IDLE -> "#034F46"
            HudPhase.LISTENING -> "#034F46"
            HudPhase.THINKING -> "#F0AE39"
            HudPhase.ACTING -> "#0B6B5E"
            HudPhase.CONFIRMING -> "#F0AE39"
            HudPhase.WATCHING -> "#5E224A"
            HudPhase.DONE -> "#034F46"
            HudPhase.ERROR -> "#9C241E"
        }
        (dotView.background as? GradientDrawable)?.setColor(Color.parseColor(dotColor))

        titleText.text = when (st.phase) {
            HudPhase.IDLE -> "SkyDive • ${st.activeMode.title}"
            HudPhase.LISTENING -> "Listening…"
            HudPhase.THINKING -> st.statusText.ifBlank { "Thinking…" }
            HudPhase.ACTING -> st.statusText.ifBlank { "Acting…" }
            HudPhase.WATCHING -> "Watching…"
            HudPhase.CONFIRMING -> "Approve? (${st.confirmation?.secondsRemaining ?: 0}s)"
            HudPhase.DONE -> "Done ✓"
            HudPhase.ERROR -> "Attention"
        }

        // Highlight active mode chip in Deep Forest Teal
        modeChips.forEach { (mode, btn) ->
            val selected = st.activeMode == mode
            (btn.background as? GradientDrawable)?.setColor(Color.parseColor(if (selected) "#034F46" else "#EFEADF"))
            btn.setTextColor(Color.parseColor(if (selected) "#FFFFFF" else "#2A2825"))
        }

        val active = st.phase !in setOf(HudPhase.IDLE, HudPhase.DONE, HudPhase.ERROR)
        timerText.visibility = if (active) View.VISIBLE else View.GONE
        timerText.text = "%d:%02d".format(st.elapsedSeconds / 60, st.elapsedSeconds % 60)
        stopBtn.visibility = if (active) View.VISIBLE else View.GONE
        micBtn.visibility = if (active) View.GONE else View.VISIBLE

        val body = when {
            st.phase == HudPhase.CONFIRMING -> st.confirmation?.description.orEmpty()
            st.phase == HudPhase.ERROR -> st.errorText.orEmpty()
            st.streamingResponse.isNotBlank() -> st.streamingResponse
            active && st.recentSteps.isNotEmpty() -> st.recentSteps.last()
            else -> ""
        }
        responseText.text = body
        responseText.visibility = if (body.isNotBlank()) View.VISIBLE else View.GONE
        actionRow.visibility = if (st.phase == HudPhase.CONFIRMING) View.VISIBLE else View.GONE

        // Collapsible Step History Drawer
        if (st.recentSteps.isNotEmpty()) {
            historyToggle.visibility = View.VISIBLE
            historyToggle.text = if (historyExpanded) "Hide steps (${st.recentSteps.size}) ▲" else "Show steps (${st.recentSteps.size}) ▼"
            historyText.text = st.recentSteps.mapIndexed { i, step -> "${i + 1}. $step" }.joinToString("\n")
            historyText.visibility = if (historyExpanded) View.VISIBLE else View.GONE
        } else {
            historyToggle.visibility = View.GONE
            historyText.visibility = View.GONE
        }

        overlayCanvas?.updateState(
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
            .setContentTitle("SkyDive is ready")
            .setContentText("Tap Stop to close the floating HUD and arrow.")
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
        overlayCanvas?.let { if (it.isAttachedToWindow) runCatching { windowManager.removeView(it) } }
        super.onDestroy()
    }
}

/**
 * Minimalist animated Skywing companion wing badge (inspired by Valen-Team/open-skydive).
 * Reacts subtly across Idle, Listening, Thinking, Acting, Confirming, Done, and Error.
 */
private class SkywingBadgeView(context: Context) : View(context) {
    private var phase: HudPhase = HudPhase.IDLE
    private var pulse = 0f
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val wingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); style = Paint.Style.FILL }
    private val path = Path()
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        addUpdateListener {
            pulse = it.animatedValue as Float
            invalidate()
        }
    }

    fun setPhase(next: HudPhase) {
        if (phase != next) {
            phase = next
            if (next in setOf(HudPhase.LISTENING, HudPhase.THINKING, HudPhase.ACTING, HudPhase.WATCHING)) {
                if (!animator.isStarted) animator.start()
            } else {
                animator.cancel()
                pulse = 0f
            }
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = (minOf(width, height) / 2f) - 1f
        bgPaint.color = Color.parseColor(
            when (phase) {
                HudPhase.ERROR -> "#9C241E"
                HudPhase.CONFIRMING, HudPhase.THINKING -> "#F0AE39"
                HudPhase.WATCHING -> "#5E224A"
                else -> "#034F46"
            }
        )
        canvas.drawCircle(cx, cy, r, bgPaint)
        val flap = if (phase == HudPhase.LISTENING || phase == HudPhase.ACTING) pulse * r * 0.18f else 0f
        path.reset()
        path.moveTo(cx - r * 0.55f, cy + r * 0.15f - flap)
        path.lineTo(cx, cy - r * 0.42f)
        path.lineTo(cx + r * 0.55f, cy + r * 0.15f - flap)
        path.lineTo(cx, cy + r * 0.05f)
        path.close()
        canvas.drawPath(path, wingPaint)
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Click-through full-screen Canvas drawing:
 * 1) Guide annotations (dual-stroke teal + ivory)
 * 2) 3x3 Recursive Aiming Grid (Valen-Team/open-skydive)
 * 3) 1-48 Numbered Controls Overlay
 * 4) Signature Animated Floating Navigation Arrow + tap ripple + swipe trail
 */
private class SkyDiveOverlayCanvas(context: Context) : View(context) {
    private var showArrow = false
    private var pointerX = 680f
    private var pointerY = 1050f
    private var pointerLabel = "Ready"
    private var rippleRadius = 0f
    private var rippleAlpha = 0
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeTrailAlpha = 0

    private var annotations: List<GuideAnnotation> = emptyList()
    private var numberedNodes: List<UiElementNode> = emptyList()
    private var gridState: GridState = GridState()

    private val arrowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.FILL }
    private val arrowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FAF8F0")
        style = Paint.Style.STROKE
        strokeWidth = 6f
        setShadowLayer(8f, 0f, 3f, Color.parseColor("#662A2825"))
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.STROKE; strokeWidth = 6f }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0B6B5E"); style = Paint.Style.STROKE; strokeWidth = 8f; strokeCap = Paint.Cap.ROUND }
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.FILL }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); textSize = 30f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val gridBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC034F46"); style = Paint.Style.STROKE; strokeWidth = 3.5f }
    private val gridFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22FAF8F0"); style = Paint.Style.FILL }
    private val gridNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); textSize = 42f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); style = Paint.Style.FILL; setShadowLayer(6f, 0f, 2f, Color.parseColor("#552A2825")) }
    private val pillBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2A2825"); textSize = 28f; isFakeBoldText = true }
    private val guideStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#034F46"); style = Paint.Style.STROKE; strokeWidth = 7f }
    private val guideOuterStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FAF8F0"); style = Paint.Style.STROKE; strokeWidth = 11f }
    private val guideFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2E034F46"); style = Paint.Style.FILL }
    private val arrowPath = Path()
    private val glideInterpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)

    fun updateState(
        showArrow: Boolean,
        annotations: List<GuideAnnotation>,
        numberedNodes: List<UiElementNode>,
        gridState: GridState
    ) {
        this.showArrow = showArrow
        this.annotations = annotations
        this.numberedNodes = numberedNodes
        this.gridState = gridState
        invalidate()
    }

    fun animateTo(tx: Float, ty: Float, label: String, tapRipple: Boolean) {
        showArrow = true
        pointerLabel = label
        val sx = pointerX; val sy = pointerY
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = glideInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                pointerX = sx + (tx - sx) * f
                pointerY = sy + (ty - sy) * f
                invalidate()
            }
            start()
        }
        if (tapRipple) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = 190L
                duration = 380L
                interpolator = OvershootInterpolator(0.8f)
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    rippleRadius = 12f + 56f * f
                    rippleAlpha = ((1f - f) * 210f).toInt().coerceIn(0, 210)
                    invalidate()
                }
                start()
            }
        }
    }

    fun animateSwipe(x1: Float, y1: Float, x2: Float, y2: Float, label: String) {
        showArrow = true
        pointerLabel = label
        swipeStartX = x1; swipeStartY = y1; swipeTrailAlpha = 200
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 340L
            interpolator = glideInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                pointerX = x1 + (x2 - x1) * f
                pointerY = y1 + (y2 - y1) * f
                swipeTrailAlpha = ((1f - f * 0.85f) * 200f).toInt().coerceIn(0, 200)
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // 1. Recursive 3x3 Aiming Grid (Valen-Team/open-skydive)
        if (gridState.active) {
            for (cell in gridState.cells) {
                val l = (cell.left / 1000f) * width
                val t = (cell.top / 1000f) * height
                val r = ((cell.left + cell.size) / 1000f) * width
                val b = ((cell.top + cell.size) / 1000f) * height
                canvas.drawRect(l, t, r, b, gridFill)
                canvas.drawRect(l, t, r, b, gridBorder)
                val cx = (l + r) / 2f
                val cy = (t + b) / 2f
                canvas.drawCircle(cx, cy, 28f, pillBg)
                canvas.drawCircle(cx, cy, 28f, pillBorder)
                canvas.drawText(cell.number.toString(), cx, cy + 14f, gridNumPaint)
            }
        }

        // 2. Guide annotations (dual-stroke teal + ivory for visibility on ANY background!)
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

        // 3. Numbered Controls Overlay (1..48)
        for (n in numberedNodes.take(48)) {
            val bx = (n.bounds.left + 20f).coerceIn(28f, width - 28f)
            val by = (n.bounds.top + 20f).coerceIn(110f, height - 28f)
            canvas.drawCircle(bx, by, 22f, badgeBg)
            canvas.drawCircle(bx, by, 22f, arrowStroke.apply { strokeWidth = 3f })
            canvas.drawText(n.id.toString(), bx, by + 10f, badgeText)
        }
        arrowStroke.strokeWidth = 6f

        if (!showArrow) return

        // 4. Swipe trail & Tap ripple
        if (swipeTrailAlpha > 5) {
            trailPaint.alpha = swipeTrailAlpha
            canvas.drawLine(swipeStartX, swipeStartY, pointerX, pointerY, trailPaint)
        }
        if (rippleAlpha > 5) {
            ripplePaint.alpha = rippleAlpha
            canvas.drawCircle(pointerX, pointerY, rippleRadius, ripplePaint)
        }

        // 5. Floating Navigation Arrow (tip sits precisely at pointerX, pointerY!)
        arrowPath.reset()
        arrowPath.moveTo(pointerX, pointerY)
        arrowPath.lineTo(pointerX + 44f, pointerY + 18f)
        arrowPath.lineTo(pointerX + 24f, pointerY + 28f)
        arrowPath.lineTo(pointerX + 14f, pointerY + 50f)
        arrowPath.close()
        canvas.drawPath(arrowPath, arrowFill)
        canvas.drawPath(arrowPath, arrowStroke)

        if (pointerLabel.isNotBlank()) {
            val tw = pillText.measureText(pointerLabel)
            val px = (pointerX + 36f).coerceIn(16f, width - tw - 48f)
            val py = (pointerY + 42f).coerceIn(120f, height - 60f)
            canvas.drawRoundRect(px - 14f, py - 28f, px + tw + 14f, py + 12f, 24f, 24f, pillBg)
            canvas.drawRoundRect(px - 14f, py - 28f, px + tw + 14f, py + 12f, 24f, 24f, pillBorder)
            canvas.drawText(pointerLabel, px, py, pillText)
        }
    }
}
