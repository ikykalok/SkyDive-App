package com.ikykalok.skydive.platform.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.agent.AgentUiState
import com.ikykalok.skydive.core.agent.GuideAnnotation
import com.ikykalok.skydive.core.agent.HudPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Top Floating Dynamic Status & Text-Response HUD (SYSTEM_ALERT_WINDOW)
 * styled strictly in the warm stationery Light Theme (DESIGN.md):
 * - Idle: compact cream pill (#FAF8F0) with status dot, mode chip, quick Mic button.
 * - Listening: expands with teal waveform (#034F46), live transcript, elapsed M:SS, Stop.
 * - Thinking / Acting / Text Response: crisp streaming text card directly at the top.
 * - Confirmation: inline countdown with Cancel / Now capsule buttons.
 * - Guide Overlay Layer: click-through transparent drawing view for circle/arrow/highlight.
 */
class TopHudOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private var hudContainer: LinearLayout? = null
    private var guideView: GuideOverlayView? = null

    private lateinit var dotView: View
    private lateinit var titleText: TextView
    private lateinit var timerText: TextView
    private lateinit var responseText: TextView
    private lateinit var actionRow: LinearLayout
    private lateinit var micBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var cancelConfirmBtn: Button
    private lateinit var nowConfirmBtn: Button

    companion object {
        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            context.startService(Intent(context, TopHudOverlayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TopHudOverlayService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        buildGuideOverlay()
        buildTopHud()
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

    private fun buildGuideOverlay() {
        val view = GuideOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        guideView = view
        windowManager.addView(view, params)
    }

    private fun buildTopHud() {
        val app = SkyDiveApplication.maybeInstance()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            elevation = dp(6).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FAF8F0")) // Elevated warm paper
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#242A2825")) // 14% ink hairline
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        dotView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#034F46"))
            }
        }
        headerRow.addView(dotView, LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) })

        titleText = TextView(this).apply {
            text = "SkyDive • Ready"
            setTextColor(Color.parseColor("#2A2825"))
            textSize = 13f
            maxLines = 1
        }
        headerRow.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        timerText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#6B6458"))
            textSize = 11.5f
            visibility = View.GONE
        }
        headerRow.addView(timerText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })

        micBtn = makeCapsuleButton("Mic", "#034F46", "#FFFFFF").apply {
            setOnClickListener { app?.agentController?.startVoiceListening() }
        }
        headerRow.addView(micBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) })

        stopBtn = makeCapsuleButton("Stop", "#9C241E", "#FFFFFF").apply {
            visibility = View.GONE
            setOnClickListener { app?.agentController?.stopActiveRun() }
        }
        headerRow.addView(stopBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)))

        root.addView(headerRow)

        responseText = TextView(this).apply {
            setTextColor(Color.parseColor("#2A2825"))
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
            maxLines = 6
        }
        root.addView(responseText)

        actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        cancelConfirmBtn = makeCapsuleButton("Cancel", "#EFEADF", "#2A2825").apply {
            setOnClickListener { app?.agentController?.confirmPending(false) }
        }
        nowConfirmBtn = makeCapsuleButton("Now", "#034F46", "#FFFFFF").apply {
            setOnClickListener { app?.agentController?.confirmPending(true) }
        }
        actionRow.addView(cancelConfirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(8) })
        actionRow.addView(nowConfirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)))
        root.addView(actionRow)

        val params = WindowManager.LayoutParams(
            resources.displayMetrics.widthPixels - dp(24),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(38)
        }

        hudContainer = root
        windowManager.addView(root, params)
    }

    private fun makeCapsuleButton(label: String, bgHex: String, fgHex: String): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(12), 0, dp(12), 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(50).toFloat()
            }
        }

    private fun observeState() {
        val app = SkyDiveApplication.maybeInstance() ?: return
        scope.launch {
            app.agentController.uiState.collect { st ->
                render(st)
            }
        }
        scope.launch {
            app.agentController.voiceController.state.collect { vs ->
                if (vs.listening && vs.partialTranscript.isNotBlank()) {
                    responseText.text = vs.partialTranscript
                    responseText.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun render(st: AgentUiState) {
        val dotColor = when (st.phase) {
            HudPhase.IDLE -> "#034F46"
            HudPhase.LISTENING -> "#034F46"
            HudPhase.THINKING -> "#F0AE39"
            HudPhase.ACTING -> "#0B6B5E"
            HudPhase.CONFIRMING -> "#F0AE39"
            HudPhase.ERROR -> "#9C241E"
        }
        (dotView.background as? GradientDrawable)?.setColor(Color.parseColor(dotColor))

        titleText.text = when (st.phase) {
            HudPhase.IDLE -> "SkyDive • ${st.activeMode.title}"
            HudPhase.LISTENING -> "Listening…"
            HudPhase.THINKING -> "Thinking…"
            HudPhase.ACTING -> "Acting (${st.activeMode.title})"
            HudPhase.CONFIRMING -> "Confirm (${st.confirmation?.secondsRemaining ?: 0}s)"
            HudPhase.ERROR -> "Attention"
        }

        val showTimer = st.phase != HudPhase.IDLE && st.phase != HudPhase.ERROR
        timerText.visibility = if (showTimer) View.VISIBLE else View.GONE
        timerText.text = "%d:%02d".format(st.elapsedSeconds / 60, st.elapsedSeconds % 60)

        val active = st.phase != HudPhase.IDLE && st.phase != HudPhase.ERROR
        stopBtn.visibility = if (active) View.VISIBLE else View.GONE
        micBtn.visibility = if (st.phase == HudPhase.IDLE || st.phase == HudPhase.ERROR) View.VISIBLE else View.GONE

        val bodyText = when {
            st.phase == HudPhase.CONFIRMING -> st.confirmation?.description.orEmpty()
            st.phase == HudPhase.ERROR -> st.errorText.orEmpty()
            st.streamingResponse.isNotBlank() -> st.streamingResponse
            st.recentSteps.isNotEmpty() && active -> st.recentSteps.last()
            else -> ""
        }
        responseText.text = bodyText
        responseText.visibility = if (bodyText.isNotBlank()) View.VISIBLE else View.GONE
        actionRow.visibility = if (st.phase == HudPhase.CONFIRMING) View.VISIBLE else View.GONE

        guideView?.setAnnotations(st.annotations)
    }

    override fun onDestroy() {
        scope.cancel()
        hudContainer?.let { runCatching { windowManager.removeView(it) } }
        guideView?.let { runCatching { windowManager.removeView(it) } }
        super.onDestroy()
    }
}

/** Transparent click-through canvas drawing Guide / Dry-run annotations. */
private class GuideOverlayView(context: Context) : View(context) {
    private var items: List<GuideAnnotation> = emptyList()
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#034F46")
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#33034F46")
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FAF8F0")
        textSize = 36f
        setShadowLayer(4f, 0f, 2f, Color.parseColor("#AA2A2825"))
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#034F46")
        style = Paint.Style.FILL
    }

    fun setAnnotations(list: List<GuideAnnotation>) {
        items = list
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (a in items) {
            when (a.kind) {
                "circle", "point" -> {
                    canvas.drawCircle(a.x1, a.y1, a.radius, fillPaint)
                    canvas.drawCircle(a.x1, a.y1, a.radius, strokePaint)
                }
                "highlight" -> {
                    canvas.drawRect(a.x1, a.y1, a.x2, a.y2, fillPaint)
                    canvas.drawRect(a.x1, a.y1, a.x2, a.y2, strokePaint)
                }
                "arrow" -> {
                    canvas.drawLine(a.x1, a.y1, a.x2, a.y2, strokePaint)
                    canvas.drawCircle(a.x2, a.y2, 16f, badgePaint)
                }
            }
            if (a.label.isNotBlank()) {
                val tw = labelPaint.measureText(a.label)
                val lx = (a.x1 - tw / 2f).coerceIn(16f, width - tw - 16f)
                val ly = (a.y1 - a.radius - 20f).coerceAtLeast(80f)
                canvas.drawRoundRect(lx - 16f, ly - 40f, lx + tw + 16f, ly + 12f, 24f, 24f, badgePaint)
                canvas.drawText(a.label, lx, ly, labelPaint)
            }
        }
    }
}
