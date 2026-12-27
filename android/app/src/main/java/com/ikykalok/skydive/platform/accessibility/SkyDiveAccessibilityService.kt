package com.ikykalok.skydive.platform.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.ConcurrentHashMap
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.safety.SafetyGate

data class UiElementNode(
    val id: Int,
    val role: String,
    val label: String,
    val bounds: Rect,
    val isPassword: Boolean,
    val packageName: String
)

/**
 * Full Android AccessibilityService powering Background & Drive modes:
 * - Semantic node extraction (#1..#N) with strict password exclusion (NEVER reads isPassword text).
 * - Identity verification before clicking node #N.
 * - Real gestures via dispatchGesture (tap, double-tap, long-press, swipe, pinch).
 * - Global actions (HOME, BACK, RECENTS, NOTIFICATIONS, QUICK_SETTINGS).
 * - Volume Down double-press within 1 second = instant kill switch.
 * - Tracks visible password field bounds so ScreenCaptureService blacks them out before encoding.
 */
class SkyDiveAccessibilityService : AccessibilityService() {

    private val nodeMap = ConcurrentHashMap<Int, AccessibilityNodeInfo>()
    private var lastVolumeDownMs = 0L

    companion object {
        @Volatile
        var instance: SkyDiveAccessibilityService? = null
            private set

        @Volatile
        var passwordRects: List<Rect> = emptyList()
            private set

        @Volatile
        var currentForegroundPackage: String = ""
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        nodeMap.clear()
        passwordRects = emptyList()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isNotBlank() && pkg != packageName) {
            currentForegroundPackage = pkg
        }
        // Keep password rects fresh on window/focus changes.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED
        ) {
            refreshPasswordRects()
        }
    }

    override fun onInterrupt() {
        SkyDiveApplication.maybeInstance()?.agentController?.stopActiveRun()
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val app = SkyDiveApplication.maybeInstance()
            if (app != null && app.agentController.currentSettings().volumeKillSwitchEnabled) {
                val now = System.currentTimeMillis()
                if (now - lastVolumeDownMs <= 1000L) {
                    app.agentController.stopActiveRun()
                    lastVolumeDownMs = 0L
                    return true
                }
                lastVolumeDownMs = now
            }
        }
        return super.onKeyEvent(event)
    }

    /** Extracts visible interactive elements (#1..#N). NEVER reads text of password fields. */
    fun extractInteractiveNodes(privatePackage: String?): List<UiElementNode> {
        val root = rootInActiveWindow ?: return emptyList()
        val rootPkg = root.packageName?.toString().orEmpty()
        if (!privatePackage.isNullOrBlank() && !rootPkg.equals(privatePackage, ignoreCase = true)) {
            return emptyList()
        }

        nodeMap.clear()
        val out = mutableListOf<UiElementNode>()
        val pwRects = mutableListOf<Rect>()
        var nextId = 1

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28 || nextId > 90) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val isPw = node.isPassword
            if (isPw && !rect.isEmpty) pwRects.add(rect)

            val interactive = node.isClickable || node.isLongClickable || node.isEditable ||
                node.isFocusable || node.isScrollable || isPw
            if (interactive && !rect.isEmpty && rect.width() > 4 && rect.height() > 4) {
                val safeLabel = if (isPw) {
                    "[password field]"
                } else {
                    (node.contentDescription?.toString()
                        ?: node.text?.toString()
                        ?: node.hintText?.toString()
                        ?: "").trim().take(80)
                }
                val role = node.className?.toString()?.substringAfterLast('.') ?: "View"
                val id = nextId++
                nodeMap[id] = node
                out.add(
                    UiElementNode(
                        id = id,
                        role = role,
                        label = safeLabel,
                        bounds = rect,
                        isPassword = isPw,
                        packageName = node.packageName?.toString().orEmpty()
                    )
                )
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)
        passwordRects = pwRects
        return out
    }

    private fun refreshPasswordRects() {
        val root = rootInActiveWindow ?: return
        val rects = mutableListOf<Rect>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24) return
            if (node.isPassword) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (!r.isEmpty) rects.add(r)
            }
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        passwordRects = rects
    }

    fun performNodeClick(id: Int, expectedLabel: String? = null): Boolean {
        val node = nodeMap[id] ?: return false
        node.refresh()
        if (!expectedLabel.isNullOrBlank() && !node.isPassword) {
            val actual = (node.contentDescription?.toString() ?: node.text?.toString() ?: "").trim()
            if (actual.isNotEmpty() && !actual.equals(expectedLabel.trim(), ignoreCase = true)) {
                return false // Node changed right before acting — refuse stale tap!
            }
        }
        if (SafetyGate.isPasswordManager(node.packageName?.toString())) return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun performNodeLongClick(id: Int): Boolean {
        val node = nodeMap[id] ?: return false
        node.refresh()
        return node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
    }

    fun performNodeFocus(id: Int): Boolean {
        val node = nodeMap[id] ?: return false
        node.refresh()
        return node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    }

    fun performNodeSetText(id: Int, text: String): Boolean {
        val node = nodeMap[id] ?: return false
        node.refresh()
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun performFocusedSetText(text: String): Boolean {
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun performNodeScroll(id: Int, forward: Boolean): Boolean {
        val node = nodeMap[id] ?: return false
        node.refresh()
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return node.performAction(action)
    }

    fun performSystemAction(action: String): Boolean = when (action.lowercase()) {
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        else -> false
    }

    fun dispatchTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun dispatchDoubleTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val s1 = GestureDescription.StrokeDescription(path, 0, 40)
        val s2 = GestureDescription.StrokeDescription(path, 90, 40)
        dispatchGesture(GestureDescription.Builder().addStroke(s1).addStroke(s2).build(), null, null)
    }

    fun dispatchLongPress(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 650)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 260L) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(80L, 1200L))
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun dispatchPinch(cx: Float, cy: Float, zoomIn: Boolean) {
        val startOffset = if (zoomIn) 60f else 220f
        val endOffset = if (zoomIn) 220f else 60f
        val p1 = Path().apply {
            moveTo(cx - startOffset, cy)
            lineTo(cx - endOffset, cy)
        }
        val p2 = Path().apply {
            moveTo(cx + startOffset, cy)
            lineTo(cx + endOffset, cy)
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0, 300))
            .addStroke(GestureDescription.StrokeDescription(p2, 0, 300))
            .build()
        dispatchGesture(g, null, null)
    }
}
