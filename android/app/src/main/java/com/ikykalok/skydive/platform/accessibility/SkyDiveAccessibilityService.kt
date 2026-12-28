package com.ikykalok.skydive.platform.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.config.AppPrivacyRule
import com.ikykalok.skydive.core.safety.SafetyGate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

data class UiElementNode(
    val id: Int,
    val role: String,
    val label: String,
    val bounds: Rect,
    val isPassword: Boolean,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val packageName: String,
    val isScrollable: Boolean = false
)

/**
 * Hardened Android AccessibilityService (`SkyDive v1.0.3`):
 * - Extracts up to 60 rich interactive elements (with clickable/editable/scrollable & coordinates).
 * - Automatic dispatchGesture fallback when ACTION_CLICK returns false (YouTube, Chrome, WebViews!).
 * - Real IME Enter / Search submission (`ACTION_IME_ENTER` on API 30+ + keyboard/suggestion button fallback!).
 * - Clipboard + ACTION_PASTE text entry fallback (restoring prior clipboard safely!).
 * - Strict password redaction & per-app privacy blocking (`EXCLUDE` / `OBSERVE_ONLY`).
 * - Double Volume-Down kill switch.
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

        @Volatile
        var lastVisibleNodes: List<UiElementNode> = emptyList()
            private set

        @Volatile
        var lastUiEventMs: Long = 0L
            private set

        private val uiEvents = MutableSharedFlow<Long>(replay = 0, extraBufferCapacity = 16)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        nodeMap.clear()
        passwordRects = emptyList()
        lastVisibleNodes = emptyList()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isNotBlank() && pkg != packageName) {
            currentForegroundPackage = pkg
        }
        val t = event.eventType
        if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            t == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            t == AccessibilityEvent.TYPE_VIEW_FOCUSED
        ) {
            val now = System.currentTimeMillis()
            lastUiEventMs = now
            uiEvents.tryEmit(now)
            if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || t == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
                runCatching { refreshPasswordRects() }
            }
        }
    }

    /**
     * Event-driven UI settle: wakes up immediately once Accessibility reports window/content changes
     * (+ tiny settle debounce) instead of wasting 1200-3500ms on blind sleep!
     */
    suspend fun awaitUiSettle(
        previousPkg: String?,
        targetPkg: String? = null,
        actionStartMs: Long = System.currentTimeMillis(),
        maxWaitMs: Long = 1250L,
        settleDebounceMs: Long = 150L
    ) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        if (!targetPkg.isNullOrBlank()) {
            while (System.currentTimeMillis() < deadline) {
                if (currentForegroundPackage.equals(targetPkg, ignoreCase = true)) break
                val rem = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
                withTimeoutOrNull(minOf(rem, 250L)) { uiEvents.first() }
            }
        } else {
            withTimeoutOrNull(maxWaitMs.coerceAtMost(900L)) {
                uiEvents.first { ts -> ts >= actionStartMs || (!previousPkg.isNullOrBlank() && currentForegroundPackage != previousPkg) }
            }
        }
        delay(settleDebounceMs.coerceIn(60L, 350L))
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

    fun extractInteractiveNodes(privatePackage: String?): List<UiElementNode> {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return emptyList()
        val rootPkg = root.packageName?.toString().orEmpty()
        val settings = SkyDiveApplication.maybeInstance()?.agentController?.currentSettings()
        if (settings != null && SafetyGate.privacyRuleFor(rootPkg, settings) == AppPrivacyRule.EXCLUDE) {
            nodeMap.clear()
            return emptyList()
        }
        if (!privatePackage.isNullOrBlank() && !rootPkg.equals(privatePackage, ignoreCase = true)) {
            return emptyList()
        }

        nodeMap.clear()
        val out = mutableListOf<UiElementNode>()
        val pwRects = mutableListOf<Rect>()
        var nextId = 1

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28 || nextId > 60) return
            if (!node.isVisibleToUser) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val isPw = node.isPassword
            if (isPw && !rect.isEmpty) pwRects.add(rect)

            val interactive = node.isClickable || node.isLongClickable || node.isEditable ||
                node.isFocusable || node.isScrollable || isPw
            if (interactive && !rect.isEmpty && rect.width() > 8 && rect.height() > 8) {
                val safeLabel = if (isPw) {
                    "[password field]"
                } else {
                    (node.contentDescription?.toString()
                        ?: node.text?.toString()
                        ?: node.hintText?.toString()
                        ?: "").trim().replace("\n", " ").take(80)
                }
                val role = node.className?.toString()?.substringAfterLast('.') ?: "View"
                val id = nextId++
                nodeMap[id] = node
                out.add(
                    UiElementNode(
                        id = id,
                        role = role,
                        label = safeLabel,
                        bounds = Rect(rect),
                        isPassword = isPw,
                        isClickable = node.isClickable || node.isLongClickable,
                        isEditable = node.isEditable,
                        packageName = node.packageName?.toString().orEmpty(),
                        isScrollable = node.isScrollable
                    )
                )
            }
            for (i in 0 until node.childCount) {
                walk(runCatching { node.getChild(i) }.getOrNull(), depth + 1)
            }
        }

        runCatching { walk(root, 0) }
        passwordRects = pwRects
        lastVisibleNodes = out
        return out
    }

    fun computeTreeHash(nodes: List<UiElementNode>): Int {
        var h = currentForegroundPackage.hashCode()
        nodes.take(40).forEach { n ->
            h = 31 * h + n.label.hashCode()
            h = 31 * h + n.bounds.centerX()
            h = 31 * h + n.bounds.centerY()
        }
        return h
    }

    fun screenContainsText(expected: String): Boolean {
        val needle = expected.trim().lowercase()
        if (needle.isEmpty()) return true
        val nodes = extractInteractiveNodes(null)
        if (nodes.any { it.label.lowercase().contains(needle) }) return true
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        var found = false
        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (found || node == null || depth > 24 || node.isPassword) return
            val txt = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").lowercase()
            if (txt.contains(needle)) {
                found = true
                return
            }
            for (i in 0 until node.childCount) scan(runCatching { node.getChild(i) }.getOrNull(), depth + 1)
        }
        runCatching { scan(root, 0) }
        return found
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
            for (i in 0 until node.childCount) walk(runCatching { node.getChild(i) }.getOrNull(), depth + 1)
        }
        walk(root, 0)
        passwordRects = rects
    }

    fun performNodeClick(id: Int, expectedLabel: String? = null, allowGestureFallback: Boolean = true): Boolean {
        val node = nodeMap[id] ?: return false
        runCatching { node.refresh() }
        val pkg = node.packageName?.toString()
        val settings = SkyDiveApplication.maybeInstance()?.agentController?.currentSettings()
        if (SafetyGate.isPasswordManager(pkg) ||
            (settings != null && SafetyGate.privacyRuleFor(pkg, settings) != AppPrivacyRule.ALLOW)
        ) {
            return false
        }

        if (!expectedLabel.isNullOrBlank() && !node.isPassword) {
            val actual = (node.contentDescription?.toString() ?: node.text?.toString() ?: "").trim()
            if (actual.isNotEmpty() && !actual.equals(expectedLabel.trim(), ignoreCase = true)) {
                return false
            }
        }

        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) return true

        var parent = runCatching { node.parent }.getOrNull()
        var hops = 0
        while (parent != null && hops < 3) {
            if (parent.isClickable && runCatching { parent.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                return true
            }
            parent = runCatching { parent.parent }.getOrNull()
            hops++
        }

        if (allowGestureFallback && !rect.isEmpty) {
            dispatchTap(rect.exactCenterX(), rect.exactCenterY())
            return true
        }
        return false
    }

    fun performNodeLongClick(id: Int): Boolean {
        val node = nodeMap[id] ?: return false
        runCatching { node.refresh() }
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) }.getOrDefault(false)) return true
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            dispatchLongPress(rect.exactCenterX(), rect.exactCenterY())
            return true
        }
        return false
    }

    fun performNodeFocus(id: Int): Boolean {
        val node = nodeMap[id] ?: return false
        runCatching { node.refresh() }
        return runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }.getOrDefault(false)
    }

    fun performNodeSetText(id: Int, text: String): Boolean {
        val node = nodeMap[id] ?: return false
        runCatching { node.refresh() }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) && !rect.isEmpty) {
            dispatchTap(rect.exactCenterX(), rect.exactCenterY())
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)) return true
        return pasteViaClipboard(node, text)
    }

    fun performFocusedSetText(text: String): Boolean {
        val focused = findBestEditableNode() ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)) return true
        return pasteViaClipboard(focused, text)
    }

    fun clearFocusedText(): Boolean {
        val focused = findBestEditableNode() ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        return runCatching { focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
    }

    /**
     * Submits a search/address bar reliably across YouTube, Chrome, Play Store & messaging apps:
     * 1. Tries API 30+ AccessibilityAction.ACTION_IME_ENTER on focused/editable node.
     * 2. Scans on-screen keyboard / toolbar for a "Search" / "Go" / "Done" button.
     * 3. Falls back to tapping bottom-right IME Enter key area when keyboard window is open.
     */
    fun performImeEnterOrSearch(): Pair<Boolean, Pair<Float, Float>?> {
        val focused = findBestEditableNode()
        if (focused != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val imeOk = runCatching {
                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }.getOrDefault(false)
            if (imeOk) {
                val r = Rect()
                focused.getBoundsInScreen(r)
                return true to (if (!r.isEmpty) r.exactCenterX() to r.exactCenterY() else null)
            }
        }

        // Check keyboard windows or visible toolbar for explicit Search/Go/Send button
        val searchLabels = setOf("search", "go", "enter", "done", "submit", "send")
        runCatching {
            for (win in windows) {
                val root = win.root ?: continue
                var foundNode: AccessibilityNodeInfo? = null
                fun scan(n: AccessibilityNodeInfo?, depth: Int) {
                    if (foundNode != null || n == null || depth > 14 || !n.isVisibleToUser) return
                    val lbl = (n.contentDescription?.toString() ?: n.text?.toString() ?: "").trim().lowercase()
                    if (lbl in searchLabels && n.isClickable && !n.isEditable) {
                        foundNode = n
                        return
                    }
                    for (i in 0 until n.childCount) scan(runCatching { n.getChild(i) }.getOrNull(), depth + 1)
                }
                scan(root, 0)
                val target = foundNode
                if (target != null) {
                    val r = Rect()
                    target.getBoundsInScreen(r)
                    val ok = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) ||
                        (!r.isEmpty && dispatchTap(r.exactCenterX(), r.exactCenterY()))
                    if (ok) return true to (if (!r.isEmpty) r.exactCenterX() to r.exactCenterY() else null)
                }
            }
        }

        // Soft keyboard bottom-right Enter/Search key fallback (works reliably on Gboard/Samsung/MIUI!)
        val hasIme = runCatching { windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD } }.getOrDefault(false)
        if (hasIme) {
            val dm = resources.displayMetrics
            val x = dm.widthPixels * 0.91f
            val y = dm.heightPixels * 0.91f
            dispatchTap(x, y)
            return true to (x to y)
        }
        return false to null
    }

    private fun findBestEditableNode(): AccessibilityNodeInfo? {
        runCatching { rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.let { return it }
        val editableId = lastVisibleNodes.firstOrNull { it.isEditable && !it.isPassword }?.id
        return if (editableId != null) nodeMap[editableId] else null
    }

    private fun pasteViaClipboard(node: AccessibilityNodeInfo, text: String): Boolean = runCatching {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previous = cm.primaryClip
        cm.setPrimaryClip(ClipData.newPlainText("skydive_input", text))
        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (previous != null) cm.setPrimaryClip(previous)
        pasted
    }.getOrDefault(false)

    fun performNodeScroll(id: Int, forward: Boolean): Boolean {
        val node = nodeMap[id] ?: return false
        runCatching { node.refresh() }
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (runCatching { node.performAction(action) }.getOrDefault(false)) return true
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        return if (forward) dispatchSwipe(cx, dm.heightPixels * 0.72f, cx, dm.heightPixels * 0.28f, 280L)
        else dispatchSwipe(cx, dm.heightPixels * 0.28f, cx, dm.heightPixels * 0.72f, 280L)
    }

    fun performSystemAction(action: String): Boolean = runCatching {
        when (action.lowercase()) {
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            else -> false
        }
    }.getOrDefault(false)

    fun dispatchTap(x: Float, y: Float): Boolean = runCatching {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 55)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }.getOrDefault(false)

    fun dispatchDoubleTap(x: Float, y: Float): Boolean = runCatching {
        val path = Path().apply { moveTo(x, y) }
        val s1 = GestureDescription.StrokeDescription(path, 0, 45)
        val s2 = GestureDescription.StrokeDescription(path, 95, 45)
        dispatchGesture(GestureDescription.Builder().addStroke(s1).addStroke(s2).build(), null, null)
    }.getOrDefault(false)

    fun dispatchLongPress(x: Float, y: Float): Boolean = runCatching {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 680)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }.getOrDefault(false)

    fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 280L): Boolean = runCatching {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(80L, 1200L))
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }.getOrDefault(false)

    fun dispatchPinch(cx: Float, cy: Float, zoomIn: Boolean): Boolean = runCatching {
        val startOffset = if (zoomIn) 60f else 220f
        val endOffset = if (zoomIn) 220f else 60f
        val p1 = Path().apply { moveTo(cx - startOffset, cy); lineTo(cx - endOffset, cy) }
        val p2 = Path().apply { moveTo(cx + startOffset, cy); lineTo(cx + endOffset, cy) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0, 300))
            .addStroke(GestureDescription.StrokeDescription(p2, 0, 300))
            .build()
        dispatchGesture(g, null, null)
    }.getOrDefault(false)
}
