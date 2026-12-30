package ai.skydive.agent.accessibility

import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.automation.PlaybackControl
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import ai.skydive.agent.core.ActivityJournal
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.capabilities.CrossScriptMatcher
import ai.skydive.agent.overlay.SkydiveCursorView
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.OverlayHighlight
import ai.skydive.agent.service.SkydiveNotificationService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelChildren
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

data class UiNodeSnapshot(
    val id: String,
    val label: String,
    val hint: String,
    val className: String,
    val viewIdResourceName: String,
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int,
    val normCenterX: Float,
    val normCenterY: Float,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean,
    val focused: Boolean,
    val password: Boolean,
    val selected: Boolean = false
) {
    val centerX: Float get() = (leftPx + rightPx) / 2f
    val centerY: Float get() = (topPx + bottomPx) / 2f
}

data class UiTreeSnapshot(
    val epochId: Long,
    val foregroundPackage: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val capturedAtMs: Long,
    val nodes: List<UiNodeSnapshot>
)

data class ActionOutcome(
    val ok: Boolean,
    val method: String,
    val detail: String,
    val epochId: Long
)

class SkydiveAccessibilityService : AccessibilityService() {

    companion object {
        private const val MAX_TREE_DEPTH = 30
        private const val WATCH_EVENTS = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED or
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
            AccessibilityEvent.TYPE_VIEW_CLICKED or
            AccessibilityEvent.TYPE_VIEW_SELECTED or
            AccessibilityEvent.TYPE_VIEW_FOCUSED

        /** Non-degenerate tap path math: ensures zero-length paths become 0.5px strokes OEMs never drop. */
        internal fun normalizeTapEndpoint(cx: Float, cy: Float, measuredLength: Float): Pair<Float, Float> =
            if (measuredLength < 0.25f) (cx + 0.5f) to (cy + 0.5f) else cx to cy

        internal fun buildNonDegenerateTapPath(cx: Float, cy: Float): Path = Path().apply {
            moveTo(cx, cy)
            val (ex, ey) = normalizeTapEndpoint(cx, cy, 0f)
            lineTo(ex, ey)
        }

        internal const val TAP_STROKE_DURATION_MS = 32L
        private const val MAX_NODES_HARD_CAP = 240
        private const val RAW_SCAN_LIMIT = 600
        private const val MAX_VISITED_NODES = 3000

        @Volatile
        var instance: SkydiveAccessibilityService? = null
            private set

        @Volatile
        var isCursorOverlayAttached: Boolean = false
            private set

        private val epochCounter = AtomicLong(1L)
        private val takeoverCounter = AtomicLong(0L)
        val adsSkippedCount = AtomicInteger(0)

        @Volatile
        private var currentForegroundPkg: String = ""

        private const val CROSS_SCRIPT_MATCH_THRESHOLD = 0.76f

        private data class TransitionExpectation(
            val targetPkg: String?,
            val expiresAtUptimeMs: Long
        )

        private val transitionRef = AtomicReference<TransitionExpectation?>(null)

        @Volatile
        var autoSkipAdsEnabled: Boolean = true

        private val MEDIA_WATCH_PACKAGES = listOf(
            "youtube", "spotify", "netflix", "mxtech", "hotstar", "jio", "vlc", "primevideo", "amazon.avod", "twitch"
        )
        private val SKIP_AD_EXACT_LABELS = setOf(
            "skip", "skip ad", "skip ads", "skip video", "skip intro", "skip recap"
        )
        private val SKIP_AD_RES_ID_HINTS = listOf(
            "skip_ad", "modern_skip_ad", "ad_skip", "skip_button", "player_skip"
        )
        private val PROMO_DISMISS_LABELS = setOf(
            "no thanks", "not now", "dismiss", "got it", "skip trial"
        )
        private val BLOCKED_AD_WORDS = listOf(
            "install", "learn more", "shop", "buy", "subscribe", "sign in", "allow", "sponsored"
        )

        fun isMediaWatchPackage(pkg: String): Boolean {
            val low = pkg.lowercase(Locale.US)
            return MEDIA_WATCH_PACKAGES.any { low.contains(it) }
        }

        fun currentEpoch(): Long = epochCounter.get()

        fun takeoverEpoch(): Long = takeoverCounter.get()

        fun bumpEpoch(reason: String, isUserTakeover: Boolean = true): Long {
            if (isUserTakeover) {
                takeoverCounter.incrementAndGet()
            }
            val next = epochCounter.incrementAndGet()
            McpState.appendLog("Epoch -> $next ($reason)")
            return next
        }

        fun foregroundPackage(): String {
            val cached = currentForegroundPkg
            val live = instance?.let { svc ->
                svc.activeWindowRoot()?.let { root ->
                    try {
                        runCatching { root.packageName?.toString() }.getOrNull().orEmpty()
                    } finally {
                        svc.recycleSafely(root)
                    }
                }
            }.orEmpty()
            if (live.isNotBlank()) {
                currentForegroundPkg = live
            }
            return live.ifBlank { cached }
        }

        fun buildCompactTreeString(tree: UiTreeSnapshot): String = buildString {
            append("APP=").append(tree.foregroundPackage)
            append(" SIZE=").append(tree.screenWidth).append('x').append(tree.screenHeight).append('\n')
            for (n in tree.nodes) {
                val kind = when {
                    n.editable -> "in"
                    n.clickable -> "btn"
                    n.scrollable -> "scr"
                    else -> "txt"
                }
                val resShort = n.viewIdResourceName.substringAfterLast('/', "").take(48)
                val x1000 = (n.normCenterX * 1000f).toInt().coerceIn(0, 1000)
                val y1000 = (n.normCenterY * 1000f).toInt().coerceIn(0, 1000)
                val zone = when {
                    y1000 <= 180 -> "TOP"
                    y1000 >= 820 -> "BOT"
                    else -> "MID"
                }
                val lbl = n.label.replace('\n', ' ').take(72)
                append('[').append(zone).append("] ")
                append(n.id).append('[').append(kind).append(']')
                if (lbl.isNotEmpty()) append(' ').append('"').append(lbl).append('"')
                if (resShort.isNotEmpty()) append(" #").append(resShort)
                if (n.selected) append(" (selected)")
                if (n.checked) append(" (checked)")
                if (n.focused) append(" (focused)")
                append(" (").append(x1000).append(',').append(y1000).append(")\n")
            }
        }

        /**
         * Reserves priority slots for Bottom Navigation Bar (y >= 82%) and Top Header (y <= 15%)
         * so Reels/Home/Search/Profile tabs are never truncated by Stories or feed posts.
         */
        internal fun prioritizeUiNodes(
            rawList: List<UiNodeSnapshot>,
            screenH: Int,
            maxNodes: Int
        ): List<UiNodeSnapshot> {
            if (rawList.isEmpty() || maxNodes <= 0) return emptyList()
            val bottomCutoff = (screenH * 0.78f).toInt()
            val topCutoff = (screenH * 0.15f).toInt()
            val bottomNav = ArrayList<UiNodeSnapshot>()
            val topHeader = ArrayList<UiNodeSnapshot>()
            val middle = ArrayList<UiNodeSnapshot>()

            for (item in rawList) {
                when {
                    (item.topPx >= bottomCutoff || (item.bottomPx >= (screenH * 0.90f).toInt() && item.topPx >= (screenH * 0.72f).toInt())) &&
                        (item.clickable || item.editable || item.label.isNotBlank() || item.viewIdResourceName.isNotBlank()) ->
                        bottomNav.add(item)
                    item.bottomPx <= topCutoff &&
                        (item.clickable || item.editable || item.label.isNotBlank()) ->
                        topHeader.add(item)
                    else -> middle.add(item)
                }
            }

            val barComparator = compareByDescending<UiNodeSnapshot> { it.clickable || it.editable }
                .thenByDescending { it.label.isNotBlank() }
                .thenByDescending { it.viewIdResourceName.isNotBlank() }
                .thenBy { it.leftPx }
            bottomNav.sortWith(barComparator)
            topHeader.sortWith(barComparator)

            val barCap = minOf(12, maxOf(4, maxNodes / 4))
            val selected = ArrayList<UiNodeSnapshot>(minOf(maxNodes, rawList.size))
            fun appendUpTo(items: List<UiNodeSnapshot>) {
                for (it in items) {
                    if (selected.size >= maxNodes) break
                    selected.add(it)
                }
            }
            appendUpTo(bottomNav.take(barCap))
            appendUpTo(topHeader.take(barCap))
            appendUpTo(middle.sortedByDescending { it.clickable || it.editable })
            if (selected.size < maxNodes && bottomNav.size > barCap) appendUpTo(bottomNav.drop(barCap))
            if (selected.size < maxNodes && topHeader.size > barCap) appendUpTo(topHeader.drop(barCap))

            selected.sortWith(compareBy<UiNodeSnapshot> { it.topPx }.thenBy { it.leftPx })
            return selected.mapIndexed { idx, item -> item.copy(id = "#P${idx + 1}") }
        }

        fun markExpectedTransition(targetPackage: String? = null, graceMs: Long = 2200L) {
            val now = SystemClock.uptimeMillis()
            val newExpiry = now + graceMs
            while (true) {
                val cur = transitionRef.get()
                // Preserve a pending explicit package transition if a generic gesture sets targetPackage=null
                val keepPkg = if (targetPackage != null) {
                    targetPackage
                } else if (cur != null && cur.targetPkg != null && now <= cur.expiresAtUptimeMs) {
                    cur.targetPkg
                } else {
                    null
                }
                val mergedExpiry = if (cur != null && now <= cur.expiresAtUptimeMs) maxOf(cur.expiresAtUptimeMs, newExpiry) else newExpiry
                if (transitionRef.compareAndSet(cur, TransitionExpectation(keepPkg, mergedExpiry))) break
            }
        }

        fun screenSize(context: Context): Pair<Int, Int> {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            return if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                maxOf(1, bounds.width()) to maxOf(1, bounds.height())
            } else if (wm != null) {
                val dm = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealMetrics(dm)
                val fallback = context.resources.displayMetrics
                val w = if (dm.widthPixels > 0) dm.widthPixels else fallback.widthPixels
                val h = if (dm.heightPixels > 0) dm.heightPixels else fallback.heightPixels
                maxOf(1, w) to maxOf(1, h)
            } else {
                val dm = context.resources.displayMetrics
                maxOf(1, dm.widthPixels) to maxOf(1, dm.heightPixels)
            }
        }
    }

    private val deadNodePenalties = ConcurrentHashMap<String, Long>()
    private val targetIds = ai.skydive.agent.automation.TargetIds()
    private data class ControlCache(val stamp: ScreenStamp, val nodes:Map<String,UiNodeSnapshot>)
    private val nodeCacheRef = AtomicReference<ControlCache?>(null)
    private fun stamp(pkg:String,window:Int) = ScreenStamp(currentEpoch(),takeoverEpoch(),pkg,window)
    private fun canRenew(epoch:Long, control:UiNodeSnapshot?=null):Boolean {
        val cache = nodeCacheRef.get() ?: return false
        if (control!=null && cache.nodes[control.id]!=control) return false
        val root = activeWindowRoot() ?: return false
        return try { cache.stamp.canRenew(epoch, stamp(root.packageName?.toString().orEmpty(),root.windowId)) }
        finally { recycleSafely(root) }
    }
    private val windowWaiters = CopyOnWriteArrayList<CountDownLatch>()
    private val lastAdScanMs = AtomicLong(0L)
    private val lastAdClickMs = AtomicLong(0L)
    private val adScanInFlight = AtomicBoolean(false)
    private val clipboardLock = Any()
    private val clipboardGen = AtomicLong(0L)
    private val heldTouchLock = Any()
    private val adWatcherExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "SkydiveAdWatcher").apply { isDaemon = true }
    }
    private val screenshotExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "SkydiveScreenshotIo").apply { isDaemon = true }
    }
    private val gestureThread = android.os.HandlerThread("DeepDiveGestureThread").apply { start() }
    private val gestureHandler = Handler(gestureThread.looper)
    private val realClickReactionSeq = AtomicLong(0L)
    private val turboScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val overlayUiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var cursorOverlayView: SkydiveCursorView? = null
    @Volatile private var reelsScrollJob: Job? = null
    @Volatile private var autoScrollJob: Job? = null

    private fun attachCursorOverlaySafely() {
        if (ai.skydive.agent.core.JarvisPolicy.sleeping) return
        if (cursorOverlayView?.isAttachedToWindow == true) return
        if (cursorOverlayView != null) detachCursorOverlaySafely()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val view = SkydiveCursorView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val added = runCatching {
            wm.addView(view, params)
            true
        }.getOrDefault(false)
        if (!added) return
        cursorOverlayView = view
        isCursorOverlayAttached = true

        overlayUiScope.launch {
            McpState.cursorEvents.collect { ev ->
                if (!McpState.appInForeground.value || McpState.inPipMode.value ||
                    (currentForegroundPkg.isNotBlank() && currentForegroundPkg!=packageName && McpState.isInLiveCall.value)) {
                    cursorOverlayView?.let { cv ->
                        if (cv.visibility != android.view.View.VISIBLE) cv.visibility = android.view.View.VISIBLE
                        cv.alpha = 1f
                        cv.point(ev.xPx, ev.yPx, ev.press, ev.travelMs, ev.label, ev.longPress)
                    }
                }
            }
        }
        overlayUiScope.launch {
            McpState.cursorClearSignal.collectLatest {
                cursorOverlayView?.hideNow()
            }
        }
        overlayUiScope.launch {
            combine(McpState.appInForeground, McpState.inPipMode) { inApp, inPip ->
                inApp && !inPip
            }.collectLatest { suppressed ->
                cursorOverlayView?.visibility = if (suppressed) android.view.View.GONE else android.view.View.VISIBLE
                if (suppressed) cursorOverlayView?.hideNow()
            }
        }
    }

    private fun previewTap(x:Float,y:Float,label:String) {
        if(Looper.myLooper()==Looper.getMainLooper()) {
            McpState.notifyCursorPoint(x,y,travelMs=55L,label=label)
            return
        }
        // Queue the preview before dispatch without blocking on a rendered frame.
        McpState.notifyCursorPoint(x,y,travelMs=40L,label=label)
        if (!isCursorOverlayAttached) mainHandler.post {
            if (!JarvisPolicy.sleeping && instance===this && !isCursorOverlayAttached) {
                runCatching { attachCursorOverlaySafely() }
                if (cursorOverlayView == null) ai.skydive.agent.overlay.OverlayService.ensureStarted(this)
            }
        }
    }

    private fun detachCursorOverlaySafely() {
        overlayUiScope.coroutineContext.cancelChildren()
        isCursorOverlayAttached = false
        val view = cursorOverlayView ?: return
        cursorOverlayView = null
        view.hideNow()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
    }

    private fun applyServiceFlags(active: Boolean) {
        val current = serviceInfo ?: return
        runCatching {
            current.apply {
                feedbackType = AccessibilityServiceInfo.FEEDBACK_VISUAL
                eventTypes = if (active) WATCH_EVENTS else 0
                notificationTimeout = 16L
                flags = flags or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            }
            serviceInfo = current
        }
    }

    private var screenRefresh: Job? = null
    private fun watchAccessibleScreen() {
        screenRefresh?.cancel()
        screenRefresh = turboScope.launch {
            val memory = ai.skydive.agent.vision.LiveScreenMemoryEngine
            while (isActive && instance === this@SkydiveAccessibilityService) {
                delay(if (McpState.isInLiveCall.value) 260L else 750L)
                if (JarvisPolicy.sleeping || McpState.mode.value == AgentMode.PAUSE ||
                    !AutomationSettings.isEnabled(applicationContext, AutomationFeature.SCREEN_CONTROL) ||
                    !getSystemService(android.os.PowerManager::class.java).isInteractive ||
                    getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) {
                    if (memory.latestSnapshot != null) memory.clearForSleep()
                    continue
                }
                if (McpState.appInForeground.value && !McpState.inPipMode.value) continue
                // Some custom players never emit content events. Refresh only the local tree.
                val age = System.currentTimeMillis() - (memory.latestSnapshot?.timestampMs ?: 0L)
                if (age >= (if (McpState.isInLiveCall.value) 220L else 650L)) runCatching { memory.refreshNow(applicationContext, includeJpeg = false) }
            }
        }
    }

    fun setDormant(value: Boolean) {
        if (value) screenRefresh?.cancel() else watchAccessibleScreen()
        if (value) {
            reelsScrollJob?.cancel()
            autoScrollJob?.cancel()
            McpState.setAutoScrollRunning(false)
            McpState.setReelsAutoScrollRunning(false)
            cancelDragHold()
            if (Looper.myLooper() == Looper.getMainLooper()) detachCursorOverlaySafely()
            else mainHandler.post { detachCursorOverlaySafely() }
        } else {
            ai.skydive.agent.overlay.OverlayService.ensureStarted(applicationContext)
            autoSkipAdsEnabled = AgentPrefs.isAutoSkipAdsEnabled(applicationContext)
            McpState.setAccessibilityConnected(true)
            activeWindowRoot()?.let { root ->
                try {
                    runCatching { root.packageName?.toString() }.getOrNull()
                        ?.takeIf { it.isNotBlank() && it != packageName }
                        ?.let { currentForegroundPkg = it }
                } finally {
                    recycleSafely(root)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) attachCursorOverlaySafely()
            else mainHandler.post { attachCursorOverlaySafely() }
            if (currentForegroundPkg.isNotBlank() && currentForegroundPkg != packageName) {
                ai.skydive.agent.vision.LiveScreenMemoryEngine.onWindowOrContentChanged(
                    applicationContext,
                    currentForegroundPkg,
                    captureVisualFrame = false
                )
            }
        }
        applyServiceFlags(!value)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        ai.skydive.agent.automation.MistakeRuleEngine.init(applicationContext)
        if (ai.skydive.agent.core.JarvisPolicy.asleep(this)) {
            applyServiceFlags(false)
            return
        }
        // Preserve view IDs, interactive windows & non-important views (critical for Instagram/Bloks/WebView icons)
        applyServiceFlags(true)
        watchAccessibleScreen()
        ai.skydive.agent.overlay.OverlayService.ensureStarted(applicationContext)
        autoSkipAdsEnabled = AgentPrefs.isAutoSkipAdsEnabled(applicationContext)
        McpState.setAccessibilityConnected(true)
        activeWindowRoot()?.let { root ->
            try {
                runCatching { root.packageName?.toString() }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { currentForegroundPkg = it }
            } finally {
                recycleSafely(root)
            }
        }
        if (currentForegroundPkg.isNotBlank() && currentForegroundPkg != packageName) {
            ai.skydive.agent.vision.LiveScreenMemoryEngine.onWindowOrContentChanged(
                applicationContext,
                currentForegroundPkg,
                captureVisualFrame = false
            )
        }
        // Native TYPE_ACCESSIBILITY_OVERLAY arrow cursor works even without SYSTEM_ALERT_WINDOW or OverlayService
        mainHandler.post { attachCursorOverlaySafely() }
        ai.skydive.agent.screen.ScreenDiagnosticLogger.record(
            ai.skydive.agent.screen.ActionPhase.IDLE,
            packageName = currentForegroundPkg,
            reason = "service_connected"
        )
        McpState.appendLog("Screen Control ready (silent visual mode)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (ai.skydive.agent.core.JarvisPolicy.sleeping) return
        if (event == null) return
        if (event.isPassword) {
            ai.skydive.agent.vision.LiveScreenMemoryEngine.clearForSleep()
            ai.skydive.agent.screen.ScreenStateEngine.clear()
            return
        }
        val pkg = event.packageName?.toString().orEmpty()
        val type = event.eventType

        reelWatch?.takeIf { it.pkg == pkg }?.let { watch ->
            if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED &&
                (event.className?.toString()?.contains("Pager") == true ||
                    Build.VERSION.SDK_INT >= 28 && kotlin.math.abs(event.scrollDeltaY) > resources.displayMetrics.heightPixels / 3)) {
                watch.scrolls.incrementAndGet()
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || type == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
                type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) watch.events.trySend(Unit)
        }

        // Track ONLY genuine click/selection/focus/window reactions (never noisy background video CONTENT_CHANGED).
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            type == AccessibilityEvent.TYPE_VIEW_SELECTED ||
            type == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            realClickReactionSeq.incrementAndGet()
            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                type == AccessibilityEvent.TYPE_VIEW_SELECTED ||
                type == AccessibilityEvent.TYPE_VIEW_FOCUSED
            ) {
                if (windowWaiters.isNotEmpty()) notifyWindowWaiters()
                if (pkg.isNotBlank() && pkg == currentForegroundPkg)
                    ai.skydive.agent.vision.LiveScreenMemoryEngine.onWindowOrContentChanged(applicationContext, pkg, false)
                return
            }
        }

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg.isNotBlank()) {
            if (!ScreenReliability.appWindow(pkg,packageName) || pkg.contains("resolver")) return
            val prev = currentForegroundPkg
            val now = SystemClock.uptimeMillis()
            if (prev.isNotBlank() && prev != pkg) {
                val exp = transitionRef.get()
                val withinGrace = exp != null && now <= exp.expiresAtUptimeMs
                val expectedPkg = exp?.targetPkg
                val matchesExpected = expectedPkg == null ||
                    expectedPkg == pkg ||
                    pkg.contains(expectedPkg, ignoreCase = true) ||
                    (isMediaWatchPackage(expectedPkg) && isMediaWatchPackage(pkg))
                val isTransientSystemUi = pkg == "com.android.systemui" ||
                    pkg.contains("inputmethod") ||
                    pkg == "android" ||
                    pkg.contains("permissioncontroller") ||
                    pkg.contains("resolver") ||
                    pkg == packageName
                if (!isTransientSystemUi) {
                    if (!withinGrace || !matchesExpected) {
                        bumpEpoch("unexpected_window_switch:$prev->$pkg", isUserTakeover = true)
                        // Stop active continuous scrolling when the user switches apps manually
                        if (autoScrollJob?.isActive == true) {
                            autoScrollJob?.cancel()
                            autoScrollJob = null
                            McpState.setAutoScrollRunning(false)
                        }
                        if (reelsScrollJob?.isActive == true) {
                            reelsScrollJob?.cancel()
                            reelsScrollJob = null
                            McpState.setReelsAutoScrollRunning(false)
                        }
                        // Invalidate work bound to the previous app without latching the entire session.
                        if (!McpState.isInLiveCall.value && !McpState.isAgentActivelyListening())
                            ai.skydive.agent.control.ExecutionControlGate.noteHumanWindowSwitch()
                        McpState.setHighlight(null)
                    } else {
                        if (expectedPkg != null && (expectedPkg == pkg || pkg.contains(expectedPkg, ignoreCase = true))) {
                            transitionRef.compareAndSet(exp, null)
                        }
                        bumpEpoch("transition:$prev->$pkg", isUserTakeover = false)
                    }
                }
            }
            if (pkg != packageName) {
                currentForegroundPkg = pkg
            }
            notifyWindowWaiters()
            maybeAutoSkipMediaAd(pkg)
            ai.skydive.agent.vision.LiveScreenMemoryEngine.onWindowOrContentChanged(
                applicationContext,
                pkg,
                captureVisualFrame = true
            )
        } else if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED || type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            // Event text can include private editor contents. Only signal the filtered tree reader.
            if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                type != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
                (pkg==packageName || pkg.contains("inputmethod") || pkg=="com.android.systemui")) return
            if (windowWaiters.isNotEmpty()) {
                notifyWindowWaiters()
            }
            val activePkg = pkg.ifBlank { currentForegroundPkg }
            if (type==AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) maybeAutoSkipMediaAd(activePkg)
            ai.skydive.agent.vision.LiveScreenMemoryEngine.onWindowOrContentChanged(
                applicationContext,
                activePkg,
                captureVisualFrame = (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED)
            )
        }
    }

    private fun maybeAutoSkipMediaAd(pkg: String) {
        if (!autoSkipAdsEnabled || !AutomationSettings.isEnabled(applicationContext, AutomationFeature.AUTO_SKIP_ADS)) return
        if (McpState.mode.value != AgentMode.ACT) return
        if (!isMediaWatchPackage(pkg)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastAdClickMs.get() < 900L) return
        if (now - lastAdScanMs.get() < 320L) return
        if (!adScanInFlight.compareAndSet(false, true)) return
        lastAdScanMs.set(now)

        adWatcherExecutor.execute {
            try {
                val res = trySkipVisibleAd(forceManual = false)
                if (res.ok) {
                    lastAdClickMs.set(SystemClock.uptimeMillis())
                    McpState.appendLog(res.detail)
                    ActivityJournal.record(applicationContext, "auto_skip", res.detail, pkg)
                }
            } finally {
                adScanInFlight.set(false)
            }
        }
    }

    /**
     * Watches the live screen for safe skippable YouTube/media ads ("Skip", "Skip Ad", "Skip ads")
     * or promo overlays ("No thanks", "Not now", "Dismiss" when Premium/trial/still-watching appears).
     * Never taps Install, Learn more, Buy, Subscribe, Sign in, or system dialogs.
     */
    fun trySkipVisibleAd(forceManual: Boolean = true): ActionOutcome {
        val root = activeWindowRoot()
            ?: return ActionOutcome(false, "skip_ad", "Couldn't read the active screen.", currentEpoch())
        val pkg = runCatching { root.packageName?.toString() }.getOrNull().orEmpty().ifBlank { currentForegroundPkg }
        if (!forceManual && !isMediaWatchPackage(pkg)) {
            recycleSafely(root)
            return ActionOutcome(false, "skip_ad", "Not a media app.", currentEpoch())
        }

        val (screenW, screenH) = screenSize(this)
        val rect = Rect()
        var targetNode: AccessibilityNodeInfo? = null
        var targetBounds = Rect()
        var targetLabel = ""
        var isExplicitAdSkip = false
        var sawPromoContext = false
        var sawStillWatching = false
        var deferredPromoNode: AccessibilityNodeInfo? = null
        var deferredPromoBounds = Rect()
        var deferredPromoLabel = ""

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || isExplicitAdSkip) return
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (visible) {
                val txt = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
                val resId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty().lowercase(Locale.US)
                val combinedLower = "$txt $desc".lowercase(Locale.US)

                if (combinedLower.contains("premium") || combinedLower.contains("free trial") || combinedLower.contains("try it free")) {
                    sawPromoContext = true
                }
                if (combinedLower.contains("still watching")) {
                    sawStillWatching = true
                }

                val isBlocked = BLOCKED_AD_WORDS.any { combinedLower.contains(it) }
                if (!isBlocked) {
                    val labelMatch = listOf(txt, desc)
                        .map { it.lowercase(Locale.US).replace(Regex("[\\s.]+"), " ").trim() }
                        .firstOrNull { it in SKIP_AD_EXACT_LABELS }
                    val resMatch = SKIP_AD_RES_ID_HINTS.any { resId.contains(it) } &&
                        !combinedLower.contains("next") &&
                        !combinedLower.contains("prev")

                    if (labelMatch != null || resMatch) {
                        runCatching { node.getBoundsInScreen(rect) }
                        if (rect.width() > 24 && rect.height() > 24 && rect.left < screenW && rect.top < screenH) {
                            val copy = obtainFreshCopy(node)
                            if (copy != null) {
                                targetNode?.let { recycleSafely(it) }
                                targetNode = copy
                                targetBounds = Rect(rect)
                                targetLabel = (txt.ifBlank { desc }).ifBlank { "Skip" }.take(32)
                                isExplicitAdSkip = true
                                return
                            }
                        }
                    }

                    val promoLabel = listOf(txt, desc)
                        .map { it.lowercase(Locale.US).replace(Regex("[\\s.]+"), " ").trim() }
                        .firstOrNull { it in PROMO_DISMISS_LABELS || (it == "yes" && sawStillWatching) }
                    if (promoLabel != null && deferredPromoNode == null) {
                        runCatching { node.getBoundsInScreen(rect) }
                        if (rect.width() > 24 && rect.height() > 24 && rect.left < screenW && rect.top < screenH) {
                            val copy = obtainFreshCopy(node)
                            if (copy != null) {
                                deferredPromoNode = copy
                                deferredPromoBounds = Rect(rect)
                                deferredPromoLabel = (txt.ifBlank { desc }).ifBlank { promoLabel }.take(32)
                            }
                        }
                    }
                }
            }

            if (runCatching { node.isPassword || node.isEditable }.getOrDefault(false)) return
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(80)
            for (i in 0 until count) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                try {
                    scan(child, depth + 1)
                } finally {
                    recycleSafely(child)
                }
            }
        }

        try {
            scan(root, 0)
        } finally {
            recycleSafely(root)
        }

        val chosenNode: AccessibilityNodeInfo?
        val chosenBounds: Rect
        val chosenLabel: String
        if (targetNode != null) {
            deferredPromoNode?.let { recycleSafely(it) }
            chosenNode = targetNode
            chosenBounds = targetBounds
            chosenLabel = targetLabel
        } else if (deferredPromoNode != null && (sawPromoContext || sawStillWatching || forceManual)) {
            chosenNode = deferredPromoNode
            chosenBounds = deferredPromoBounds
            chosenLabel = deferredPromoLabel
        } else {
            deferredPromoNode?.let { recycleSafely(it) }
            return ActionOutcome(false, "skip_ad", "No skippable ad or popup visible right now.", currentEpoch())
        }

        val ok = try {
            McpState.notifyCursorPoint(chosenBounds.exactCenterX(),chosenBounds.exactCenterY(),press=true,travelMs=55L,label="Skip")
            val clickable = findClickableAncestorOrSelf(chosenNode)
            val clicked = if (clickable != null) {
                try {
                    runCatching { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                } finally {
                    if (clickable !== chosenNode) recycleSafely(clickable)
                }
            } else false

            if (clicked) {
                true
            } else {
                val (cx, cy) = clampPoint(chosenBounds.exactCenterX(), chosenBounds.exactCenterY())
                dispatchGestureSync(buildNonDegenerateTapPath(cx, cy), TAP_STROKE_DURATION_MS)
            }
        } finally {
            recycleSafely(chosenNode)
        }

        if (ok) {
            val totalSkipped = adsSkippedCount.incrementAndGet()
            McpState.setAdsSkippedCount(totalSkipped)
        }

        val appLabel = resolveAppLabel(pkg)
        return ActionOutcome(
            ok = ok,
            method = if (ok) "skip_ad" else "skip_ad_failed",
            detail = if (ok) "Skipped \"$chosenLabel\" on $appLabel." else "Found \"$chosenLabel\" but couldn't tap it.",
            epochId = currentEpoch()
        )
    }

    private data class CaptureTarget(val pkg: String, val windowId: Int)
    private data class CachedShot(val target: CaptureTarget, val at: Long, val width: Int, val height: Int)

    private data class VisualRead(val scope:CaptureTarget,val epoch:Long,val time:Long,val proof:VisualTapProof)
    private val visualRead = AtomicReference<VisualRead?>(null)

    internal fun rememberVisualRead(pkg:String, bytes:ByteArray) {
        visualRead.set(null)
        val shot = cachedShot ?: return
        if (shot.target.pkg!=pkg || safeCaptureTarget()!=shot.target ||
            SystemClock.elapsedRealtime()-shot.at !in 0L..1500L) return
        val proof = VisualTapProof.from(bytes) ?: return
        visualRead.set(VisualRead(shot.target,currentEpoch(),shot.at,proof))
    }

    /** One attempt on a custom-drawn icon only after a matching visual read in this call. */
    internal fun pressVisualPoint(x:Float,y:Float,label:String,expectedEpoch:Long?):Boolean {
        val read=visualRead.getAndSet(null) ?: return false
        fun valid() = currentEpoch()==read.epoch && (expectedEpoch==null || expectedEpoch==read.epoch) &&
            McpState.mode.value==AgentMode.ACT && McpState.isInLiveCall.value && !McpState.callMuted.value &&
            !ai.skydive.agent.control.ExecutionControlGate.isUserPaused() &&
            SystemClock.elapsedRealtime()-read.time in 0L..4500L && safeCaptureTarget()==read.scope
        if (!valid() || label.isBlank() ||
            SafetyFloorAndTaintGuard.evaluateAction("tap",targetLabel=label).decision!=SafetyFloorAndTaintGuard.GateDecision.ALLOW)
            return false
        val (w,h)=screenSize(this)
        val shot=captureScreenJpeg(maxWidth=1080,quality=84,reuseIfFreshMs=0L) ?: return false
        val fresh=VisualTapProof.from(shot.first.readBytes()) ?: return false
        if (!read.proof.agrees(fresh,x/w,y/h)) return false
        val tree=captureUiTree(220,updateActionCache=false)
        if (tree.foregroundPackage!=read.scope.pkg || tree.nodes.any {
            it.password || it.editable && it.focused || (ai.skydive.agent.automation.TapTarget.contains(it,x,y) &&
                (it.editable || it.clickable && (it.label.isNotBlank() || it.hint.isNotBlank() ||
                    it.viewIdResourceName.isNotBlank()) || !it.scrollable && it.label.isNotBlank()))
        } || !valid()) return false
        McpState.notifyCursorPoint(x,y,press=true,travelMs=55L,label=label)
        return dispatchGestureSync(buildNonDegenerateTapPath(x,y),55L)
    }

    @Volatile private var cachedShot: CachedShot? = null
    @Volatile private var nextCaptureAt = 0L
    @Volatile private var shotIntervalMs = 350L
    private val shotBusy = AtomicBoolean(false)
    @Volatile private var pendingSharedCaptureUntil = 0L
    @Volatile var lastScreenshotErrorCode: Int = 0
        private set

    /** Revalidate on completion as the foreground window can change during capture. */
    private fun safeCaptureTarget(): CaptureTarget? = runCatching {
        if (JarvisPolicy.asleep(this) || McpState.mode.value == AgentMode.PAUSE ||
            !AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL) ||
            getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked ||
            !getSystemService(android.os.PowerManager::class.java).isInteractive) return null
        val root = activeWindowRoot() ?: return null
        try {
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg.isBlank() || pkg == packageName || JarvisPolicy.protected(this, pkg)) return null
            val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            try { if (focus?.isPassword == true) return null }
            finally { focus?.let { recycleSafely(it) } }
            val windowId = root.windowId
            if (windowId < 0) return null
            val blocked = windows.any { win ->
                if (win.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) return@any false
                val other = win.root ?: return@any false
                try {
                    JarvisPolicy.protected(this, other.packageName?.toString().orEmpty())
                } finally { recycleSafely(other) }
            }
            if (blocked) null else CaptureTarget(pkg, windowId)
        } finally { recycleSafely(root) }
    }.getOrNull()

    internal fun stillSharingWindow(pkg: String): Boolean =
        currentForegroundPkg == pkg && !McpState.appInForeground.value && McpState.isInLiveCall.value &&
            McpState.mode.value != AgentMode.PAUSE && !JarvisPolicy.sleeping &&
            AgentPrefs.isAiConsentAccepted(this) && AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL) &&
            ai.skydive.agent.vision.LiveScreenMemoryEngine.latestSnapshot?.packageName == pkg

    internal fun permitsLiveWindow(pkg: String): Boolean =
        !McpState.appInForeground.value && AgentPrefs.isAiConsentAccepted(this) &&
            McpState.isInLiveCall.value && safeCaptureTarget()?.pkg == pkg


    /** Local progress sampling never creates a JPEG or waits on a second capture. */
    private fun captureReelFrame(expectedPackage: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || shotBusy.get() ||
            SystemClock.elapsedRealtime() < maxOf(nextCaptureAt, pendingSharedCaptureUntil) ||
            !AutomationSettings.isEnabled(this, AutomationFeature.REELS_AUTOMATION)) return
        val target = safeCaptureTarget()?.takeIf { it.pkg == expectedPackage } ?: return
        requestScreenFrame(target, null, 0, 0)
    }

    fun captureScreenJpeg(
        maxWidth: Int = 1080,
        quality: Int = 84,
        reuseIfFreshMs: Long = 0L,
        waitForSlot: Boolean = true
    ): Pair<File, Pair<Int, Int>>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val target = safeCaptureTarget() ?: return null
        val file = File(applicationContext.cacheDir, "skydive_latest_screen.jpg")
        val deadline = SystemClock.elapsedRealtime() + 1_200L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val cached = cachedShot
            if (cached != null && reuseIfFreshMs > 0L && cached.target == target &&
                now - cached.at in 0L..reuseIfFreshMs && file.length() > 100L) {
                return file to (cached.width to cached.height)
            }
            if (Looper.myLooper() == Looper.getMainLooper()) return null
            if (!shotBusy.get() && now >= nextCaptureAt) break
            if (!waitForSlot || now >= deadline) return null
            // A JPEG also feeds the Reel detector. Reserve the next available slot briefly
            // so regular progress samples cannot starve a simultaneous live call.
            pendingSharedCaptureUntil = minOf(deadline, maxOf(now, nextCaptureAt) + 90L)
            try { Thread.sleep((nextCaptureAt - now).coerceIn(20L, 100L)) }
            catch (_: InterruptedException) { Thread.currentThread().interrupt(); return null }
            if (safeCaptureTarget() != target) return null
        }
        return requestScreenFrame(target, file, maxWidth, quality)
    }

    /** API 34+ captures the app window underneath our HUD. Never blink or move UI to capture it.
     * On older devices the system supplies the composed display, including visible overlays. */
    private fun requestScreenFrame(
        target: CaptureTarget, file: File?, maxWidth: Int, quality: Int
    ): Pair<File, Pair<Int, Int>>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !shotBusy.compareAndSet(false, true)) return null
        val now = SystemClock.elapsedRealtime()
        if (now < nextCaptureAt) {
            shotBusy.set(false)
            return null
        }
        nextCaptureAt = now + shotIntervalMs
        pendingSharedCaptureUntil = 0L
        val latch = CountDownLatch(1)
        val timedOut = AtomicBoolean(false)
        val result = AtomicReference<Pair<File, Pair<Int, Int>>?>(null)
        lastScreenshotErrorCode = 0
        val timeout = Runnable {
            if (timedOut.compareAndSet(false, true)) {
                shotBusy.set(false)
                latch.countDown()
            }
        }
        fun complete() {
            mainHandler.removeCallbacks(timeout)
            if (timedOut.compareAndSet(false, true)) {
                shotBusy.set(false)
                latch.countDown()
            }
        }
        mainHandler.postDelayed(timeout, 2_500L)
        val callback = object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                val buffer = screenshot.hardwareBuffer
                var hardware: Bitmap? = null
                var soft: Bitmap? = null
                var scaled: Bitmap? = null
                var temp: File? = null
                try {
                    if (timedOut.get() || safeCaptureTarget() != target) return
                    hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return
                    val bitmap = hardware.copy(Bitmap.Config.ARGB_8888, false) ?: return
                    soft = bitmap
                    if (McpState.reelsAutoScrollRunning.value &&
                        AutomationSettings.isEnabled(applicationContext, AutomationFeature.REELS_AUTOMATION)) {
                        runCatching { onReelFrame(bitmap, target.pkg) }
                    }
                    if (file == null || timedOut.get()) return
                    val scale = maxWidth.coerceIn(320, 1440).toDouble() / maxOf(bitmap.width, bitmap.height)
                    val output = if (scale < 1.0) Bitmap.createScaledBitmap(
                        bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                        (bitmap.height * scale).toInt().coerceAtLeast(1), true
                    ) else bitmap
                    scaled = output
                    val tmp = File.createTempFile("screen-", ".jpg", file.parentFile)
                    temp = tmp
                    val encoded = FileOutputStream(tmp).use {
                        output.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 92), it)
                    }
                    if (!encoded || tmp.length() <= 100L || timedOut.get() || safeCaptureTarget() != target) return
                    if (!tmp.renameTo(file)) return
                    cachedShot = CachedShot(target, SystemClock.elapsedRealtime(), output.width, output.height)
                    if (shotIntervalMs > 350L) {
                        shotIntervalMs = (shotIntervalMs - 50L).coerceAtLeast(350L)
                    }
                    result.set(file to (output.width to output.height))
                } catch (_: Exception) {
                    // Capture can be revoked or the hardware buffer can become unavailable.
                } finally {
                    temp?.delete()
                    if (scaled !== soft) scaled?.recycle()
                    soft?.recycle()
                    hardware?.recycle()
                    buffer.close()
                    complete()
                }
            }

            override fun onFailure(errorCode: Int) {
                if (!timedOut.get()) {
                    lastScreenshotErrorCode = errorCode
                    if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        shotIntervalMs = (shotIntervalMs + 150L).coerceAtMost(1_100L)
                        nextCaptureAt = SystemClock.elapsedRealtime() + shotIntervalMs
                    }
                }
                complete()
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) takeScreenshotOfWindow(target.windowId, screenshotExecutor, callback)
            else takeScreenshot(Display.DEFAULT_DISPLAY, screenshotExecutor, callback)
        } catch (_: Exception) {
            complete()
        }
        if (file == null) return null
        try {
            if (!latch.await(2_500L, TimeUnit.MILLISECONDS)) { timeout.run(); return null }
        } catch (_: InterruptedException) {
            timeout.run()
            Thread.currentThread().interrupt()
            return null
        }
        return result.get()?.takeIf { safeCaptureTarget() == target }
    }

    override fun onInterrupt() {
        bumpEpoch("accessibility_interrupt", isUserTakeover = true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        screenRefresh?.cancel()
        autoScrollJob?.cancel()
        autoScrollJob = null
        reelsScrollJob?.cancel()
        reelsScrollJob = null
        McpState.setAutoScrollRunning(false)
        McpState.setReelsAutoScrollRunning(false)
        if (instance === this) {
            instance = null
            McpState.setAccessibilityConnected(false)
        }
        detachCursorOverlaySafely()
        nodeCacheRef.set(null)
        ai.skydive.agent.screen.ScreenStateEngine.clear()
        notifyWindowWaiters()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        screenRefresh?.cancel()
        autoScrollJob?.cancel()
        autoScrollJob = null
        reelsScrollJob?.cancel()
        reelsScrollJob = null
        McpState.setAutoScrollRunning(false)
        McpState.setReelsAutoScrollRunning(false)
        if (instance === this) {
            instance = null
            McpState.setAccessibilityConnected(false)
        }
        detachCursorOverlaySafely()
        overlayUiScope.cancel()
        nodeCacheRef.set(null)
        ai.skydive.agent.screen.ScreenStateEngine.clear()
        notifyWindowWaiters()
        adWatcherExecutor.shutdownNow()
        screenshotExecutor.shutdownNow()
        runCatching { gestureThread.quitSafely() }
        McpState.appendLog("Screen Control disconnected")
        super.onDestroy()
    }

    /**
     * Event-driven early-exit settle wait after clicks (34..110ms) or app launches (110..390ms).
     * Never blocks main thread.
     */
    fun awaitUiSettle(minWaitMs: Long = 34L, maxWaitMs: Long = 110L, preFp: Long = 0L): Long {
        if (Looper.myLooper() == Looper.getMainLooper()) return 0L
        val start = SystemClock.elapsedRealtime()
        val safeMin = minWaitMs.coerceIn(10L, 400L)
        val safeMax = maxWaitMs.coerceAtLeast(safeMin).coerceAtMost(900L)
        val baselineFp = if (preFp != 0L) preFp else computeQuickUiFingerprint()
        waitForWindowChange(safeMin)
        if (baselineFp != 0L && computeQuickUiFingerprint() != baselineFp) {
            return SystemClock.elapsedRealtime() - start
        }
        val remaining = (safeMax - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(0L)
        if (remaining > 0L) {
            waitForWindowChange(remaining)
        }
        return SystemClock.elapsedRealtime() - start
    }

    fun waitForWindowChange(timeoutMs: Long = 1500L): Boolean {
        val capped = timeoutMs.coerceIn(12L, 10_000L)
        val latch = CountDownLatch(1)
        windowWaiters.add(latch)
        return try {
            latch.await(capped, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } finally {
            windowWaiters.remove(latch)
        }
    }

    /**
     * Event-driven wait until a visible UI node matching [query] appears on screen.
     */
    fun waitForText(query: String, exact: Boolean = false, timeoutMs: Long = 5000L): UiNodeSnapshot? {
        val needle = query.trim().lowercase(Locale.US)
        if (needle.isEmpty()) return null
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(100L, 15_000L)
        while (true) {
            val tree = captureUiTree(maxNodes = 100)
            val hit = tree.nodes.firstOrNull { n ->
                val lbl = n.label.lowercase(Locale.US)
                val hint = n.hint.lowercase(Locale.US)
                if (exact) {
                    lbl == needle || hint == needle
                } else {
                    lbl.contains(needle) || hint.contains(needle) ||
                        (n.label.isNotBlank() && CrossScriptMatcher.scoreCrossScriptMatch(query, n.label) >= CROSS_SCRIPT_MATCH_THRESHOLD)
                }
            }
            if (hit != null) return hit
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) return null
            waitForWindowChange(minOf(remaining, 350L))
        }
    }

    private fun notifyWindowWaiters() {
        for (latch in windowWaiters) {
            latch.countDown()
        }
    }

    fun resolveCachedNode(nodeId: String): UiNodeSnapshot? = nodeCacheRef.get()?.nodes?.get(nodeId)

    /**
     * Generates a friendly 1-line human summary of what is currently visible on screen.
     */
    fun quickScreenSummary(): String {
        val snap = captureUiTree(maxNodes = 28)
        val appName = resolveAppLabel(snap.foregroundPackage)
        val highlights = snap.nodes
            .map { it.label.trim() }
            .filter { it.length in 2..36 }
            .distinct()
            .take(5)
        return if (highlights.isEmpty()) {
            "You're on $appName."
        } else {
            "You're on $appName — I can see ${highlights.joinToString(", ")}."
        }
    }

    /**
     * Finds and taps a visible UI element using domain-aware semantic scoring
     * (prevents Reels->DM and Subscribe->Bell misclicks and avoids stale virtual-node aborts).
     */
    fun tapByText(
        query: String,
        exact: Boolean = false,
        guideOnly: Boolean = false,
        expectedEpoch: Long? = null
    ): ActionOutcome {
        val freshEpoch = if (expectedEpoch!=null && expectedEpoch!=currentEpoch() && canRenew(expectedEpoch))
            currentEpoch() else expectedEpoch
        checkEpochOrReturn(freshEpoch)?.let { return it }
        val rawQuery = query.trim()
        val needle = rawQuery.lowercase(Locale.US)
        if (needle.isEmpty()) {
            return ActionOutcome(false, "tap_text", "Please tell me which button text to tap.", currentEpoch())
        }

        if (!guideOnly && ai.skydive.agent.automation.ScreenCommands.isSend(rawQuery)) return clickSendButtonReliable()
        val tree = captureUiTree(220)
        if (freshEpoch!=null && tree.epochId!=freshEpoch)
            return ActionOutcome(false,"stale_target","The target app changed.",currentEpoch())
        val effectiveQuery = ai.skydive.agent.automation.SemanticNodeScorer.resolveEffectiveQuery(tree.foregroundPackage, rawQuery)
        val effectiveLower = effectiveQuery.lowercase(Locale.US)

        if (!guideOnly && effectiveLower in setOf("reel", "reels", "reels tab", "reel option", "clips_tab")) {
            ai.skydive.agent.automation.ScreenCommands.reelsTab(tree)?.let { node ->
                return tapSnapshot(tree, node)
            }
            if (ai.skydive.agent.automation.InstagramVoice.instagram(tree.foregroundPackage))
                return ActionOutcome(false, "ambiguous_target", "No verified Reels tab.", currentEpoch())
        }

        val named = if (exact) ai.skydive.agent.automation.TapTarget.named(tree.nodes, effectiveQuery)
            else ai.skydive.agent.automation.ScreenVoice.matches(tree, effectiveQuery)
        if (named.size > 1) return ActionOutcome(false, "ambiguous_target",
            "Several buttons have that name. Say show numbers.", currentEpoch())
        if (!exact && named.isEmpty()) {
            val semanticHit = ai.skydive.agent.automation.SemanticNodeScorer.findBestSemanticNode(
                query = effectiveQuery,
                nodes = if (guideOnly) tree.nodes else tree.nodes.filter { it.clickable },
                screenH = tree.screenHeight,
                appPackage = tree.foregroundPackage,
                deadNodePenalties = deadNodePenalties
            ) ?: if (!guideOnly) {
                ai.skydive.agent.automation.SemanticNodeScorer.findBestSemanticNode(
                    query = effectiveQuery,
                    nodes = tree.nodes.filter { !it.clickable && !it.editable && !it.scrollable && !it.password && it.label.isNotBlank() },
                    screenH = tree.screenHeight,
                    appPackage = tree.foregroundPackage,
                    deadNodePenalties = deadNodePenalties
                )
            } else null
            if (semanticHit != null) {
                if (guideOnly) {
                    val (screenW, screenH) = screenSize(this)
                    val l = semanticHit.leftPx.coerceIn(0, screenW).toFloat()
                    val t = semanticHit.topPx.coerceIn(0, screenH).toFloat()
                    val r = semanticHit.rightPx.coerceIn(l.toInt(), screenW).toFloat()
                    val b = semanticHit.bottomPx.coerceIn(t.toInt(), screenH).toFloat()
                    McpState.setHighlight(OverlayHighlight(l, t, r, b, semanticHit.label.ifBlank { effectiveQuery }))
                    return ActionOutcome(true, "guide_highlight", "Highlighted \"${semanticHit.label.ifBlank { effectiveQuery }}\".", currentEpoch())
                }
                return tapNodeOrPoint(semanticHit.id, null, null, tree.epochId, semanticHit, requestedLabel = effectiveQuery)
            }
        }

        // Use the same unique, live, clickable target for exact taps and guide previews.
        val hit = named.singleOrNull()?.takeIf { node ->
            ai.skydive.agent.automation.MistakeRuleEngine.scoreAdjustment(tree.foregroundPackage, effectiveQuery, node) > -500 &&
                (!ai.skydive.agent.automation.ScreenCommands.isChatControl(effectiveQuery) ||
                    !ai.skydive.agent.automation.ScreenCommands.shared(node)) &&
                ai.skydive.agent.automation.SemanticNodeScorer.areNodeAndLabelCompatibleForApp(
                    tree.foregroundPackage, effectiveQuery, node, tree.screenHeight)
        }
        if (hit == null) {
            // Direct fallback for non-clickable labels & canvas-drawn channel/button titles in Act mode!
            if (!guideOnly && McpState.mode.value == AgentMode.ACT && Looper.myLooper() != Looper.getMainLooper()) {
                val fgNow = tree.foregroundPackage
                val rowMode = ai.skydive.agent.automation.ScreenCommands.isMessagingPackage(fgNow) ||
                    ai.skydive.agent.automation.VisibleVoiceTap.hasRowRole(effectiveQuery)
                val fallbackMsg = ai.skydive.agent.automation.VisibleVoiceTap.tryTap(this, fgNow, effectiveQuery, rowMode) {
                    McpState.mode.value == AgentMode.ACT && foregroundPackage() == fgNow && !JarvisPolicy.asleep(this)
                }
                if (fallbackMsg != null) {
                    val okFallback = fallbackMsg.startsWith("Tapped", ignoreCase = true)
                    return ActionOutcome(okFallback, if (okFallback) "visible_voice_tap" else "tap_text_failed", fallbackMsg, currentEpoch())
                }
            }
            return ActionOutcome(false, "ambiguous_target",
                "I need one visible button. Say “show numbers” to choose it.", currentEpoch())
        }
        if (guideOnly) {
            McpState.setHighlight(OverlayHighlight(hit.leftPx.toFloat(), hit.topPx.toFloat(),
                hit.rightPx.toFloat(), hit.bottomPx.toFloat(), hit.label))
            return ActionOutcome(true, "guide_highlight", "Highlighted ${hit.label}.", currentEpoch())
        }
        return tapNodeOrPoint(hit.id, null, null, tree.epochId, hit, requestedLabel = effectiveQuery)
    }

    private fun performVerifiedClick(
        node: AccessibilityNodeInfo,
        bounds: Rect,
        labelForCursor: String,
        send: Boolean = false,
        preApproved: Boolean = false,
        stillValid: () -> Boolean = { true }
    ): Pair<Boolean, String> {
        val identity = Triple(node.viewIdResourceName, node.text?.toString(), node.contentDescription?.toString())
        val live = Rect()
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || node.isPassword ||
            identity != Triple(node.viewIdResourceName, node.text?.toString(), node.contentDescription?.toString()))
            return false to "changed_target"
        node.getBoundsInScreen(live)
        val fg = foregroundPackage()
        if (live != bounds || live.width() <= 2 || live.height() <= 2 ||
            node.packageName?.toString() != fg || JarvisPolicy.protected(this, fg) ||
            McpState.mode.value != AgentMode.ACT || JarvisPolicy.asleep(this)) return false to "changed_target"
        if (send && (!isEffectivelyClickable(node) || node.isEditable ||
            !ai.skydive.agent.automation.ScreenCommands.sendControl(identity.first.orEmpty(),
                identity.second.orEmpty(), identity.third.orEmpty()))) return false to "changed_send"
        val x = live.exactCenterX()
        val y = live.exactCenterY()
        val (w, h) = screenSize(this)
        if (x !in 0f..<w.toFloat() || y !in 0f..<h.toFloat()) return false to "offscreen"
        // A slow UI response alone never justifies replaying a state-changing action.
        if (!isEffectivelyClickable(node) || !AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL) ||
            getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked ||
            !getSystemService(android.os.PowerManager::class.java).isInteractive)
            return false to "unavailable_target"
        val root = activeWindowRoot() ?: return false to "missing_window"
        val active = try { root.windowId == node.windowId && root.packageName?.toString() == fg }
            finally { recycleSafely(root) }
        if (!active) return false to "changed_window"
        val wasSelected = runCatching { node.isSelected }.getOrDefault(false)
        val wasChecked = runCatching { node.isChecked }.getOrDefault(false)
        val wasCheckable = runCatching { node.isCheckable }.getOrDefault(false)
        // Start the arrow at the verified target even when the app rejects ACTION_CLICK.
        // The press animation is reserved for an accepted action.
        previewTap(x,y,labelForCursor.take(24))
        val sequence = realClickReactionSeq.get()
        val epoch = currentEpoch()
        val syntheticLabel = labelForCursor.isBlank() || ai.skydive.agent.automation.TapTarget.isSyntheticId(labelForCursor)
        val sensitive = send || isSensitiveControlLabel(labelForCursor) ||
            isSensitiveControlLabel(identity.second.orEmpty()) ||
            isSensitiveControlLabel(identity.third.orEmpty())
        val navigation = !sensitive && !wasSelected && !wasCheckable &&
            live.width() < w * 0.56f && live.height() < h * 0.30f &&
            ScreenReliability.safeNavigation(labelForCursor, identity.first.orEmpty())
        val retryableButton = !sensitive && !wasCheckable && !node.isEditable && !node.isScrollable &&
            (navigation || (live.width() < w * 0.72f && live.height() < h * 0.25f))
        val offMain = Looper.myLooper()!=Looper.getMainLooper()
        val before = if (offMain) computeQuickUiFingerprint() else 0L
        if (currentEpoch()!=epoch || foregroundPackage()!=fg || !node.refresh() ||
            !node.isVisibleToUser || !node.isEnabled || !isEffectivelyClickable(node) ||
            Rect().also(node::getBoundsInScreen)!=live ||
            identity!=Triple(node.viewIdResourceName,node.text?.toString(),node.contentDescription?.toString()) ||
            McpState.mode.value!=AgentMode.ACT || JarvisPolicy.asleep(this)) {
            McpState.appendLog("Tap skipped: changed_target ($labelForCursor)")
            return false to "changed_target"
        }
        if(!stillValid()) {
            McpState.appendLog("Tap skipped: caller_invalid ($labelForCursor)")
            return false to "changed_target"
        }
        val accepted = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            .getOrNull() ?: run {
            McpState.appendLog("Tap failed: click_unknown ($labelForCursor)")
            return false to "click_unknown"
        }
        if (accepted) McpState.notifyCursorPoint(x,y,press=true,travelMs=72L,label=labelForCursor.take(24))
        val unchanged = if (accepted && before!=0L && retryableButton) {
            val deadline = SystemClock.elapsedRealtime()+95L
            while (sequence==realClickReactionSeq.get() && currentEpoch()==epoch) {
                val left = deadline-SystemClock.elapsedRealtime()
                if (left<=0 || Thread.currentThread().isInterrupted) break
                SystemClock.sleep(minOf(left,15L))
            }
            currentEpoch()==epoch && sequence==realClickReactionSeq.get() && !Thread.currentThread().isInterrupted &&
                computeQuickUiFingerprint()==before
        } else false
        // Retry once via real gesture when ACTION_CLICK is rejected, or on an unchanged safe non-destructive button.
        // A send, call, pay, delete, toggle, or submission is never dispatched a second time after acceptance.
        val result = if (accepted && (!retryableButton || !unchanged)) true to "ACTION_CLICK" else {
            val gateAllowed = preApproved ||
                SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = if (syntheticLabel) "" else labelForCursor).decision ==
                SafetyFloorAndTaintGuard.GateDecision.ALLOW
            if (send || node.isEditable || node.isScrollable || !gateAllowed) {
                McpState.appendLog("Tap failed: click_rejected ($labelForCursor)")
                return false to "click_rejected"
            }
            // If ACTION_CLICK returned true and any reaction happened meanwhile, never double-tap.
            if (accepted && sequence != realClickReactionSeq.get()) {
                return true to "ACTION_CLICK"
            }
            val liveIdentity = runCatching {
                Triple(node.viewIdResourceName, node.text?.toString(), node.contentDescription?.toString())
            }.getOrNull()
            val liveNodeOk = runCatching {
                node.refresh() && node.isVisibleToUser && node.isEnabled && !node.isPassword && !node.isEditable &&
                    liveIdentity == identity &&
                    Rect().also(node::getBoundsInScreen) == live &&
                    node.isSelected == wasSelected && node.isChecked == wasChecked
            }.getOrDefault(false)
            if (!liveNodeOk || foregroundPackage() != fg || currentEpoch() != epoch ||
                McpState.mode.value != AgentMode.ACT || JarvisPolicy.asleep(this) ||
                JarvisPolicy.protected(this, fg) ||
                getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked ||
                !AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL)) {
                McpState.appendLog("Tap failed: changed_target ($labelForCursor)")
                return false to "changed_target"
            }
            val fresh = runCatching { captureUiTree(220, updateActionCache = false) }.getOrNull()
            if (fresh != null && fresh.nodes.any {
                (it.password && it.focused) ||
                    (it.password && ai.skydive.agent.automation.TapTarget.contains(it, x, y))
            }) {
                McpState.appendLog("Tap blocked: password_overlay ($labelForCursor)")
                return false to "password_blocked"
            }
            McpState.notifyCursorPoint(x, y, press = false, travelMs = 55L, label = labelForCursor.take(24))
            val gestOk = dispatchGestureSync(buildNonDegenerateTapPath(x, y), TAP_STROKE_DURATION_MS)
            if (!gestOk) McpState.appendLog("Tap failed: gesture_cancelled ($labelForCursor)")
            gestOk to "verified_gesture"
        }
        if (result.first && result.second == "verified_gesture") McpState.notifyCursorPoint(x, y, press = true, travelMs = 96L, label = labelForCursor.take(24))
        return result
    }

    private fun isSensitiveControlLabel(raw: String): Boolean {
        val low = raw.trim().lowercase(Locale.US)
        if (low.isEmpty()) return false
        if (ai.skydive.agent.automation.ScreenCommands.isSend(low)) return true
        return Regex(
            """(?i)(?<![\p{L}\p{N}])(?:send|pay|payment|buy|purchase|checkout|order|transfer|delete|remove|uninstall|erase|wipe|reset|format|call|dial|submit|publish|tweet|post|reply|confirm|approve|allow|grant|भेजें|डिलीट|पेमेंट|कॉल)(?![\p{L}\p{N}])"""
        ).containsMatchIn(low)
    }

    /**
     * BFS fingerprint capturing top bars, feed labels, and bottom-nav selection states
     * so swallowed clicks on Litho/Bloks tab bars are detected reliably in <2 ms.
     */
    private fun computeQuickUiFingerprint(): Long {
        val root = activeWindowRoot() ?: return 0L
        val labels = ArrayList<String>(64)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        var visited = 0
        val pkg = runCatching { root.packageName?.toString() }.getOrNull().orEmpty()
        val winId = runCatching { root.windowId }.getOrDefault(-1)
        queue.addLast(root to 0)
        try {
            while (queue.isNotEmpty() && labels.size < 64 && visited < 420) {
                val (n, depth) = queue.removeFirst()
                visited++
                try {
                    if (depth <= 18) {
                        val isPwd = runCatching { n.isPassword }.getOrDefault(false)
                        if (!isPwd) {
                            val t = runCatching { n.text?.toString() }.getOrNull().orEmpty().trim()
                            val d = runCatching { n.contentDescription?.toString() }.getOrNull().orEmpty().trim()
                            val resShort = runCatching { n.viewIdResourceName }.getOrNull().orEmpty().substringAfterLast('/', "")
                            val tag = t.ifBlank { d }.ifBlank { resShort }.take(24)
                            if (t.isNotEmpty()) labels.add(t.take(32))
                            else if (d.isNotEmpty()) labels.add(d.take(32))
                            if (runCatching { n.isSelected }.getOrDefault(false)) labels.add("SEL:$tag")
                            if (runCatching { n.isChecked }.getOrDefault(false)) labels.add("CHK:$tag")
                            if (runCatching { n.isFocused }.getOrDefault(false)) labels.add("FOC:$tag")
                            if (depth < 18 && labels.size < 64) {
                                val cc = runCatching { n.childCount }.getOrDefault(0).coerceAtMost(40)
                                for (i in 0 until cc) {
                                    val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
                                    queue.addLast(c to (depth + 1))
                                }
                            }
                        }
                    }
                } finally {
                    recycleSafely(n)
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                recycleSafely(queue.removeFirst().first)
            }
        }
        return SafetyFloorAndTaintGuard.computeUiFingerprint(pkg, winId, labels)
    }

    fun buildCompactTreeString(tree: UiTreeSnapshot): String = Companion.buildCompactTreeString(tree)

    /** Require one enabled Send action beside the same unchanged draft. */
    fun clickSendButtonReliable(expected: UiNodeSnapshot? = null, expectedDraft: String? = null,
                                expectedPackage: String? = null, expectedEpoch: Long? = null): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        if (McpState.mode.value != AgentMode.ACT) return ActionOutcome(false, "click_send", "Switch to Act mode first.", currentEpoch())
        if (!AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL))
            return ActionOutcome(false, "click_send", "Enable Screen Control first.", currentEpoch())
        val initialPackage = foregroundPackage()
        val initialEpoch = currentEpoch()
        if ((expectedPackage != null && initialPackage != expectedPackage) ||
            (expectedEpoch != null && initialEpoch != expectedEpoch) ||
            JarvisPolicy.protected(this, initialPackage)) {
            return ActionOutcome(false, "click_send", "The active app or screen changed before Send.", currentEpoch())
        }
        val root = activeWindowRoot()
            ?: return ActionOutcome(false, "click_send", "Screen Control cannot read the active chat window.", currentEpoch())
        val rootPkg = runCatching { root.packageName?.toString() }.getOrNull().orEmpty()
        if (rootPkg != initialPackage) {
            recycleSafely(root)
            return ActionOutcome(false, "click_send", "The active chat window changed before Send.", currentEpoch())
        }
        val (screenW, screenH) = screenSize(this)
        val rect = Rect()

        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        var composerRect: Rect? = null
        var composer: AccessibilityNodeInfo? = null
        var draft = ""
        var visited = 0
        val bandTolPx = (resources.displayMetrics.density * 56f).toInt().coerceAtLeast(60)

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_TREE_DEPTH || ++visited > MAX_VISITED_NODES) return
            val pwd = runCatching { SafetyFloorAndTaintGuard.isSecureOrPasswordNode(node) }.getOrDefault(true)
            if (pwd) return
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (visible) {
                runCatching { node.getBoundsInScreen(rect) }
                val valid = rect.width() > 16 && rect.height() > 16 && rect.left >= 0 && rect.top >= 0 &&
                    rect.centerY() <= screenH && rect.centerX() <= screenW
                if (valid) {
                    val editable = runCatching { node.isEditable }.getOrDefault(false)
                    val enabled = runCatching { node.isEnabled }.getOrDefault(false)
                    val clickable = runCatching { node.isClickable }.getOrDefault(false)
                    val nodePkg = runCatching { node.packageName?.toString() }.getOrNull()
                    // Keyboard-open chats push composer EditText as high as ~24% of screen height
                    if (editable && enabled && nodePkg == initialPackage && rect.top >= screenH * 0.24f) {
                        if (composerRect == null || rect.bottom > composerRect!!.bottom) {
                            val copy = obtainFreshCopy(node)
                            if (copy != null) {
                                composerRect = Rect(rect)
                                composer?.let { recycleSafely(it) }
                                composer = copy
                                val showingHint = runCatching { node.isShowingHintText }.getOrDefault(false)
                                draft = if (showingHint) "" else runCatching { node.text?.toString() }.getOrNull().orEmpty()
                            }
                        }
                    }
                    val resId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty().lowercase(Locale.US)
                    val txt = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim().lowercase(Locale.US)
                    val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim().lowercase(Locale.US)
                    if (!editable && enabled && clickable &&
                        nodePkg == initialPackage &&
                        ai.skydive.agent.automation.ScreenCommands.sendControl(resId, txt, desc)) {
                        obtainFreshCopy(node)?.let { candidates.add(it to Rect(rect)) }
                    }
                }
            }
            val cc = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(80)
            for (i in 0 until cc) {
                if (visited >= MAX_VISITED_NODES) break
                val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
                try { scan(c, depth + 1) } finally { recycleSafely(c) }
            }
        }

        try {
            scan(root, 0)
        } finally {
            recycleSafely(root)
        }

        val comp = composerRect
        val chosenPair = candidates.singleOrNull { (_, bounds) ->
            comp != null && draft.isNotBlank() &&
                bounds.centerY() in (comp.top - bandTolPx / 2)..(comp.bottom + bandTolPx / 2)
        }
        return try {
            val field = composer
            val unchanged = field != null && runCatching {
                field.refresh() && field.isVisibleToUser && field.isEditable &&
                    field.isEnabled && field.packageName?.toString() == initialPackage &&
                    !SafetyFloorAndTaintGuard.isSecureOrPasswordNode(field) && !field.isShowingHintText &&
                    field.text?.toString() == draft && Rect().also { field.getBoundsInScreen(it) } == comp
            }.getOrDefault(false)
            if (!unchanged || chosenPair == null ||
                (expectedDraft != null && draft != expectedDraft) ||
                (expectedPackage != null && initialPackage != expectedPackage) ||
                (expectedEpoch != null && initialEpoch != expectedEpoch) ||
                (expected != null && !chosenPair.second.contains(expected.centerX.toInt(), expected.centerY.toInt())) ||
                initialPackage != foregroundPackage() || initialEpoch != currentEpoch() ||
                !AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL) ||
                JarvisPolicy.protected(this, initialPackage) ||
                McpState.mode.value != AgentMode.ACT || JarvisPolicy.asleep(this)) {
                ActionOutcome(
                    ok = false,
                    method = "click_send",
                    detail = "Could not find an active Send button on screen (make sure the message box has text).",
                    epochId = currentEpoch()
                )
            } else {
                val (targetNode, targetRect) = chosenPair
                val res = targetNode.viewIdResourceName.orEmpty().substringAfterLast('/')
                val send = UiNodeSnapshot("send", "Send", "", "Button", res, targetRect.left, targetRect.top,
                    targetRect.right, targetRect.bottom, targetRect.exactCenterX() / screenW,
                    targetRect.exactCenterY() / screenH, true, false, false, false, false, false)
                val memory = ai.skydive.agent.automation.MistakeRuleEngine
                if (memory.scoreAdjustment(initialPackage, "send", send) <= -500)
                    return ActionOutcome(false, "target_veto", "You marked this Send control as incorrect.", currentEpoch())
                val (ok, method) = performVerifiedClick(targetNode, targetRect, "Send", send = true) {
                    field!=null && field.refresh() && field.isVisibleToUser && field.isEnabled && field.isEditable &&
                        !field.isPassword && field.text?.toString()==draft && field.windowId==targetNode.windowId &&
                        foregroundPackage()==initialPackage && currentEpoch()==initialEpoch
                }
                if (ok) memory.recordUiAction(initialPackage, "tap", "send", send.id, send.label, res,
                    send.normCenterX, send.normCenterY, "", realClickReactionSeq.get())
                ActionOutcome(
                    ok = ok,
                    method = method,
                    detail = if (ok) "Clicked Send." else "Found Send button but tap was interrupted.",
                    epochId = currentEpoch()
                )
            }
        } finally {
            composer?.let { recycleSafely(it) }
            candidates.forEach { recycleSafely(it.first) }
        }
    }

    /**
     * Long-presses a UI node by node_id, visible text, or (x, y) coordinates.
     */
    fun longPress(
        nodeId: String? = null,
        textQuery: String? = null,
        xPx: Float? = null,
        yPx: Float? = null,
        durationMs: Long = 650L,
        expectedEpoch: Long? = null
    ): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        markExpectedTransition(null, 1800L)

        var fallbackX: Float? = xPx
        var fallbackY: Float? = yPx
        var targetLabel = textQuery.orEmpty()

        if (!textQuery.isNullOrBlank()) {
            val found = findNodeByTextInternal(textQuery.trim().lowercase(Locale.US), exact = false)
            if (found != null) {
                val (node, bounds, lbl) = found
                targetLabel = lbl
                fallbackX = bounds.exactCenterX()
                fallbackY = bounds.exactCenterY()
                try {
                    val longClickable = findLongClickableAncestorOrSelf(node)
                    if (longClickable != null) {
                        val (lx, ly) = clampPoint(bounds.exactCenterX(), bounds.exactCenterY())
                        McpState.notifyCursorPoint(lx, ly, press = true, travelMs = 80L, label = lbl.take(22), longPress = true)
                        val ok = try {
                            runCatching { longClickable.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) }.getOrDefault(false)
                        } finally {
                            if (longClickable !== node) recycleSafely(longClickable)
                        }
                        if (ok) {
                            return ActionOutcome(true, "ACTION_LONG_CLICK", "Long-pressed \"$lbl\"", currentEpoch())
                        }
                    }
                } finally {
                    recycleSafely(node)
                }
            }
        }

        val snapshot = nodeId?.let { resolveCachedNode(it) }
        if (snapshot != null) {
            targetLabel = snapshot.label.ifBlank { snapshot.id }
            if (fallbackX == null) fallbackX = snapshot.centerX
            if (fallbackY == null) fallbackY = snapshot.centerY
            val freshNode = findFreshNode(snapshot)
            if (freshNode != null) {
                try {
                    val longClickable = findLongClickableAncestorOrSelf(freshNode)
                    if (longClickable != null) {
                        val (lx, ly) = clampPoint(fallbackX ?: snapshot.centerX, fallbackY ?: snapshot.centerY)
                        McpState.notifyCursorPoint(lx, ly, press = true, travelMs = 80L, label = targetLabel.take(22), longPress = true)
                        val ok = try {
                            runCatching { longClickable.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) }.getOrDefault(false)
                        } finally {
                            if (longClickable !== freshNode) recycleSafely(longClickable)
                        }
                        if (ok) {
                            return ActionOutcome(true, "ACTION_LONG_CLICK", "Long-pressed $targetLabel", currentEpoch())
                        }
                    }
                } finally {
                    recycleSafely(freshNode)
                }
            }
        }

        if (fallbackX == null || fallbackY == null || !fallbackX.isFinite() || !fallbackY.isFinite()) {
            return ActionOutcome(false, "long_press", "Couldn't locate that target to long-press.", currentEpoch())
        }
        val (cx, cy) = clampPoint(fallbackX, fallbackY)
        McpState.notifyCursorPoint(cx, cy, press = true, travelMs = 14L, label = targetLabel.ifBlank { "Hold" }.take(22), longPress = true)
        val ok = dispatchGestureSync(buildNonDegenerateTapPath(cx, cy), durationMs.coerceIn(450L, 2000L))
        val desc = targetLabel.ifBlank { "(${cx.roundToInt()}, ${cy.roundToInt()})" }
        return ActionOutcome(
            ok = ok,
            method = "dispatchGesture",
            detail = if (ok) "Long-pressed $desc" else "Long-press didn't go through.",
            epochId = currentEpoch()
        )
    }

    /**
     * Performs a fast double-tap gesture (useful for liking Reels/Shorts, zooming photos/maps, or YouTube seek).
     */
    fun doubleTap(
        nodeId: String? = null,
        xPx: Float? = null,
        yPx: Float? = null,
        expectedEpoch: Long? = null
    ): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        markExpectedTransition(null, 1500L)

        val snap = nodeId?.let { resolveCachedNode(it) }
        val (w, h) = screenSize(this)
        val tx = xPx ?: snap?.centerX ?: (w * 0.5f)
        val ty = yPx ?: snap?.centerY ?: (h * 0.5f)
        val (cx, cy) = clampPoint(tx, ty)
        McpState.notifyCursorPoint(cx, cy, press = true, travelMs = 70L, label = snap?.label?.ifBlank { "2x Tap" }?.take(22) ?: "2x Tap")

        val p1 = buildNonDegenerateTapPath(cx, cy)
        val p2 = buildNonDegenerateTapPath(cx, cy)
        val s1 = GestureDescription.StrokeDescription(p1, 0L, TAP_STROKE_DURATION_MS)
        val s2 = GestureDescription.StrokeDescription(p2, 125L, TAP_STROKE_DURATION_MS)
        val gesture = GestureDescription.Builder().addStroke(s1).addStroke(s2).build()
        val ok = dispatchBuiltGestureSync(gesture, 200L)
        return ActionOutcome(
            ok = ok,
            method = "doubleTapGesture",
            detail = if (ok) "Double-tapped (${cx.roundToInt()}, ${cy.roundToInt()})" else "Double-tap failed.",
            epochId = currentEpoch()
        )
    }

    /**
     * True simultaneous 2-finger pinch/spread gesture (`scale > 1f` zooms in, `scale < 1f` zooms out).
     */
    fun pinchZoom(
        scale: Float,
        centerX: Float? = null,
        centerY: Float? = null,
        durationMs: Long = 220L,
        expectedEpoch: Long? = null
    ): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        if (!scale.isFinite() || scale <= 0f) {
            return ActionOutcome(false, "pinch_zoom", "Pinch scale must be a positive number (e.g. 1.8 to zoom in, 0.5 to zoom out).", currentEpoch())
        }
        val (w, h) = screenSize(this)
        val (cx, cy) = clampPoint(centerX ?: (w * 0.5f), centerY ?: (h * 0.5f))
        val minSpan = minOf(w, h) * 0.08f
        val maxSpan = minOf(w, h) * 0.34f
        val clampedScale = scale.coerceIn(0.3f, 3.0f)

        val startHalf: Float
        val endHalf: Float
        if (clampedScale >= 1f) {
            startHalf = minSpan
            endHalf = (minSpan * clampedScale).coerceIn(minSpan + 24f, maxSpan)
        } else {
            startHalf = maxSpan
            endHalf = (maxSpan * clampedScale).coerceIn(minSpan, maxSpan - 24f)
        }

        val (f1StartX, f1StartY) = clampPoint(cx - startHalf, cy - startHalf * 0.6f)
        val (f1EndX, f1EndY) = clampPoint(cx - endHalf, cy - endHalf * 0.6f)
        val (f2StartX, f2StartY) = clampPoint(cx + startHalf, cy + startHalf * 0.6f)
        val (f2EndX, f2EndY) = clampPoint(cx + endHalf, cy + endHalf * 0.6f)

        val dur = durationMs.coerceIn(140L, 650L)
        val path1 = Path().apply { moveTo(f1StartX, f1StartY); lineTo(f1EndX, f1EndY) }
        val path2 = Path().apply { moveTo(f2StartX, f2StartY); lineTo(f2EndX, f2EndY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path1, 0L, dur))
            .addStroke(GestureDescription.StrokeDescription(path2, 0L, dur))
            .build()

        val ok = dispatchBuiltGestureSync(gesture, dur)
        val verb = if (clampedScale >= 1f) "Zoomed in" else "Zoomed out"
        return ActionOutcome(
            ok = ok,
            method = "pinchGesture",
            detail = if (ok) "$verb (${String.format(Locale.US, "%.1fx", clampedScale)})" else "Pinch gesture was interrupted.",
            epochId = currentEpoch()
        )
    }

    /**
     * Authoritative live application window root shared across reading, targeting, and execution.
     * Delegates selection logic to [ai.skydive.agent.screen.AccessibilityTreeReader] /
     * [ai.skydive.agent.screen.ActiveWindowResolver] so overlays, IME, and system chrome are
     * never misread as the target app.
     */
    internal fun activeWindowRoot(): AccessibilityNodeInfo? {
        val (decision, root) = ai.skydive.agent.screen.AccessibilityTreeReader.resolveWindowDecision(this)
        if (decision is ai.skydive.agent.screen.ActiveWindowResolver.Decision.Selected) {
            return root
        }
        root?.let(::recycleSafely)
        return null
    }

    internal fun captureScreenSnapshot(maxNodes: Int = 280): ai.skydive.agent.screen.ScreenSnapshot? =
        ai.skydive.agent.screen.AccessibilityTreeReader.readSnapshot(this, maxNodes)

    internal fun executeUnifiedTap(
        query: String,
        kind: ai.skydive.agent.screen.ScreenTargetResolver.TargetKind = ai.skydive.agent.screen.ScreenTargetResolver.TargetKind.BUTTON,
        zoneHint: String = "",
        preApproved: Boolean = false,
        allowVisualOcr: Boolean = true,
        stillAllowed: () -> Boolean = { true },
        verifyPostcondition: ((
            ai.skydive.agent.screen.ScreenSnapshot,
            ai.skydive.agent.screen.ScreenSnapshot,
            ai.skydive.agent.screen.ScreenElement
        ) -> ai.skydive.agent.screen.ActionVerifier.VerificationResult)? = null
    ): ActionOutcome = ai.skydive.agent.screen.ScreenActionCoordinator.executeTapByQuery(
        service = this,
        query = query,
        kind = kind,
        zoneHint = zoneHint,
        preApproved = preApproved,
        allowVisualOcr = allowVisualOcr,
        gestureHandler = gestureHandler,
        stillAllowed = stillAllowed,
        verifyPostcondition = verifyPostcondition
    )

    private fun extractDescendantLabel(node: AccessibilityNodeInfo, maxDepth: Int = 4): String {
        val q = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        var visited = 0
        var numericFallback = ""
        val cc0 = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(12)
        for (i in 0 until cc0) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            q.addLast(c to 1)
        }
        try {
            while (q.isNotEmpty() && visited < 28) {
                val (cur, d) = q.removeFirst()
                visited++
                try {
                    if (runCatching { cur.isPassword }.getOrDefault(false)) continue
                    val t = runCatching { cur.text?.toString() }.getOrNull().orEmpty().trim()
                    if (t.isNotEmpty()) {
                        // Prefer a descriptive label (e.g. "Documents") over a bare item count badge (e.g. "215").
                        if (t.any { it.isLetter() }) return t
                        if (numericFallback.isEmpty()) numericFallback = t
                    }
                    val desc = runCatching { cur.contentDescription?.toString() }.getOrNull().orEmpty().trim()
                    if (desc.isNotEmpty()) {
                        if (desc.any { it.isLetter() }) return desc
                        if (numericFallback.isEmpty()) numericFallback = desc
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val hint = runCatching { cur.hintText?.toString() }.getOrNull().orEmpty().trim()
                        if (hint.isNotEmpty()) {
                            if (hint.any { it.isLetter() }) return hint
                            if (numericFallback.isEmpty()) numericFallback = hint
                        }
                    }
                    if (d < maxDepth) {
                        val cc = runCatching { cur.childCount }.getOrDefault(0).coerceAtMost(8)
                        for (i in 0 until cc) {
                            val next = runCatching { cur.getChild(i) }.getOrNull() ?: continue
                            q.addLast(next to (d + 1))
                        }
                    }
                } finally {
                    recycleSafely(cur)
                }
            }
        } finally {
            while (q.isNotEmpty()) recycleSafely(q.removeFirst().first)
        }
        return numericFallback
    }

    private fun findNodeByTextInternal(
        needleLower: String,
        exact: Boolean
    ): Triple<AccessibilityNodeInfo, Rect, String>? {
        val root = activeWindowRoot() ?: return null
        val (screenW, screenH) = screenSize(this)
        val rect = Rect()
        var matchedNode: AccessibilityNodeInfo? = null
        var ambiguousExact = false
        var matchedBounds = Rect()
        var matchedLabel = ""
        var bestScore = Int.MIN_VALUE
        var visited = 0

        // BFS guarantees sibling bottom-nav tabs (Home, Search, Reels, Profile) and top bars
        // are always visited before deep RecyclerView feed subtrees exhaust the budget.
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        try {
            while (queue.isNotEmpty() && visited < MAX_VISITED_NODES) {
                val (node, depth) = queue.removeFirst()
                visited++
                try {
                    if (depth > MAX_TREE_DEPTH) continue
                    val isPwd = runCatching { node.isPassword }.getOrDefault(false)
                    if (isPwd) continue
                    val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
                    val clickable = runCatching { node.isClickable }.getOrDefault(false)
                    val resShort = runCatching { node.viewIdResourceName }.getOrNull().orEmpty().substringAfterLast('/', "").trim()
                    if (visible) {
                        val txt = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
                        val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
                        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            runCatching { node.hintText?.toString() }.getOrNull().orEmpty().trim()
                        } else ""
                        // Hoist first child label onto small empty clickable icon wrappers (never full-width phone-number rows)
                        val childLabel = if (clickable && txt.isEmpty() && desc.isEmpty() && hint.isEmpty()) {
                            runCatching { node.getBoundsInScreen(rect) }
                            val area = rect.width().toLong() * rect.height().toLong()
                            val screenArea = (screenW.toLong() * screenH.toLong()).coerceAtLeast(1L)
                            if (area < (screenArea * 15L / 100L)) extractDescendantLabel(node, maxDepth = 2) else ""
                        } else ""

                        val candidates = listOf(
                            txt to true,
                            desc to true,
                            hint to true,
                            childLabel to true,
                            resShort to false
                        ).filter { it.first.isNotEmpty() }

                        for ((cand, isVisibleLabel) in candidates) {
                            val lower = cand.lowercase(Locale.US)
                            val isExact = lower == needleLower
                            val isContains = !exact && lower.contains(needleLower)
                            val crossScore = if (!exact && !isExact && !isContains) {
                                CrossScriptMatcher.scoreCrossScriptMatch(needleLower, cand)
                            } else 0f
                            if (isExact || isContains || crossScore >= CROSS_SCRIPT_MATCH_THRESHOLD) {
                                runCatching { node.getBoundsInScreen(rect) }
                                if (rect.width() > 2 && rect.height() > 2 && rect.left < screenW && rect.top < screenH && rect.right > 0 && rect.bottom > 0) {
                                    val basePts = when {
                                        isExact -> 100
                                        isContains -> 65
                                        else -> (crossScore * 55f).toInt()
                                    }
                                    val score = basePts + (if (clickable) 80 else 0) + (if (isVisibleLabel) 5 else 0) + 10 - depth
                                    if (exact && matchedNode != null && rect != matchedBounds) ambiguousExact = true
                                    if (score > bestScore) {
                                        val copy = obtainFreshCopy(node)
                                        if (copy != null) {
                                            matchedNode?.let { recycleSafely(it) }
                                            matchedNode = copy
                                            matchedBounds = Rect(rect)
                                            matchedLabel = (if (isVisibleLabel) cand else txt.ifBlank { desc }.ifBlank { hint }.ifBlank { childLabel }.ifBlank { resShort }).take(60)
                                            bestScore = score
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (depth < MAX_TREE_DEPTH) {
                        val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(80)
                        for (i in 0 until count) {
                            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                            queue.addLast(child to (depth + 1))
                        }
                    }
                } finally {
                    recycleSafely(node)
                }
            }
        } finally {
            while (queue.isNotEmpty()) recycleSafely(queue.removeFirst().first)
        }
        val hit = matchedNode ?: return null
        if (ambiguousExact) { recycleSafely(hit); return null }
        return Triple(hit, matchedBounds, matchedLabel)
    }

    fun captureUiTree(maxNodes: Int = 90, fullLabels: Boolean = false, updateActionCache: Boolean = true): UiTreeSnapshot {
        val (screenW, screenH) = screenSize(this)
        val cappedMax = maxNodes.coerceIn(1, MAX_NODES_HARD_CAP)
        val root = activeWindowRoot()
        val pkg = runCatching { root?.packageName?.toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: currentForegroundPkg
        if (pkg.isNotBlank()) {
            currentForegroundPkg = pkg
        }

        if (JarvisPolicy.protected(this, pkg)) {
            recycleSafely(root)
            throw SecurityException("Private screen blocked")
        }
        val readStamp = stamp(pkg,root?.windowId ?: -1)
        val rawList = ArrayList<UiNodeSnapshot>(minOf(RAW_SCAN_LIMIT, 96))
        val rect = Rect()
        var visitedCount = 0

        if (root != null) {
            // BFS ensures sibling Bottom Navigation Bar & Top Bar controls are always visited
            // before deep Stories/Feed RecyclerView descendants consume RAW_SCAN_LIMIT.
            val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
            queue.addLast(root to 0)
            try {
                while (queue.isNotEmpty() && rawList.size < RAW_SCAN_LIMIT && visitedCount < MAX_VISITED_NODES) {
                    val (node, depth) = queue.removeFirst()
                    visitedCount++
                    try {
                        if (depth <= MAX_TREE_DEPTH) {
                            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
                            if (visible) {
                                runCatching { node.getBoundsInScreen(rect) }
                                val validBounds = rect.width() > 2 && rect.height() > 2 &&
                                    rect.right > 0 && rect.bottom > 0 &&
                                    rect.left < screenW && rect.top < screenH

                                if (validBounds) {
                                    val clickable = isEffectivelyClickable(node)
                                    val editable = runCatching { node.isEditable }.getOrDefault(false)
                                    val scrollable = runCatching { node.isScrollable }.getOrDefault(false)
                                    val checkable = runCatching { node.isCheckable }.getOrDefault(false)
                                    val checked = runCatching { node.isChecked }.getOrDefault(false)
                                    val focused = runCatching { node.isFocused }.getOrDefault(false)
                                    val password = runCatching { SafetyFloorAndTaintGuard.isSecureOrPasswordNode(node) }.getOrDefault(false)

                                    val showingHint = editable && runCatching { node.isShowingHintText }.getOrDefault(false)
                                    val rawNodeText = if (password) "" else runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
                                    val rawText = if (showingHint) "" else rawNodeText
                                    val contentDesc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
                                    val rawHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        runCatching { node.hintText?.toString() }.getOrNull().orEmpty().trim()
                                    } else {
                                        ""
                                    }
                                    val hint = rawHint.ifBlank { if (showingHint) rawNodeText else "" }
                                    val resId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
                                    val cls = runCatching { node.className?.toString() }.getOrNull().orEmpty().substringAfterLast('.')

                                    val label = when {
                                        password -> ""
                                        fullLabels && editable -> rawText
                                        fullLabels -> listOf(rawText, contentDesc).filter(String::isNotBlank).distinct().joinToString(" ")
                                        rawText.isNotEmpty() -> rawText
                                        contentDesc.isNotEmpty() -> contentDesc
                                        hint.isNotEmpty() -> hint
                                        clickable || checkable -> {
                                            val area = rect.width().toLong() * rect.height().toLong()
                                            val screenArea = (screenW.toLong() * screenH.toLong()).coerceAtLeast(1L)
                                            if (area < (screenArea * 35L / 100L)) extractDescendantLabel(node, maxDepth = 4) else ""
                                        }
                                        else -> ""
                                    }.take(if (fullLabels) 2048 else 160)

                                    val inBottomNavBand = rect.top >= (screenH * 0.78f) && rect.centerY() <= screenH
                                    val isInteractive = clickable || editable || scrollable || checkable
                                    val hasUsefulContext = label.isNotEmpty() && (isInteractive || depth <= 10 || inBottomNavBand)

                                    if (isInteractive || hasUsefulContext) {
                                        val clampedLeft = rect.left.coerceIn(0, screenW)
                                        val clampedTop = rect.top.coerceIn(0, screenH)
                                        val clampedRight = rect.right.coerceIn(clampedLeft, screenW)
                                        val clampedBottom = rect.bottom.coerceIn(clampedTop, screenH)
                                        if ((clampedRight - clampedLeft) >= 12 && (clampedBottom - clampedTop) >= 12) {
                                        val cx = (clampedLeft + clampedRight) / 2f
                                        val cy = (clampedTop + clampedBottom) / 2f

                                        rawList.add(
                                            UiNodeSnapshot(
                                                id = "",
                                                label = label,
                                                hint = hint.take(120),
                                                className = cls,
                                                viewIdResourceName = resId,
                                                leftPx = clampedLeft,
                                                topPx = clampedTop,
                                                rightPx = clampedRight,
                                                bottomPx = clampedBottom,
                                                normCenterX = (cx / screenW.toFloat()).coerceIn(0f, 1f),
                                                normCenterY = (cy / screenH.toFloat()).coerceIn(0f, 1f),
                                                clickable = clickable,
                                                editable = editable,
                                                scrollable = scrollable,
                                                checked = checked,
                                                focused = focused,
                                                password = password,
                                                selected = runCatching { node.isSelected }.getOrDefault(false)
                                            )
                                        )
                                        }
                                    }
                                }
                            }

                            val skipChildren = runCatching { node.isPassword || node.isEditable }.getOrDefault(false)
                            if (!skipChildren && depth < MAX_TREE_DEPTH && rawList.size < RAW_SCAN_LIMIT) {
                                val childCount = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(80)
                                for (i in 0 until childCount) {
                                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                                    queue.addLast(child to (depth + 1))
                                }
                            }
                        }
                    } finally {
                        recycleSafely(node)
                    }
                }
            } finally {
                while (queue.isNotEmpty()) {
                    recycleSafely(queue.removeFirst().first)
                }
            }
        }

        val selected = prioritizeUiNodes(rawList, screenH, cappedMax)
        val prioritized = if (updateActionCache) targetIds.assign(pkg, selected) else selected
        if (updateActionCache) {
            val newCache = HashMap<String, UiNodeSnapshot>(prioritized.size)
            for (snap in prioritized) {
                newCache[snap.id] = snap
            }
            nodeCacheRef.set(ControlCache(readStamp,newCache))
        }

        return UiTreeSnapshot(
            epochId = readStamp.epoch,
            foregroundPackage = pkg,
            screenWidth = screenW,
            screenHeight = screenH,
            capturedAtMs = System.currentTimeMillis(),
            nodes = prioritized
        )
    }

    /** A file title is often a TextView inside a clickable row with its own overflow menu.
     * Follow the actual parent chain, never infer a parent from intersecting rectangles. */
    internal fun tapFileGrid(pkg:String,key:String,current:()->Boolean):String {
        val epoch=currentEpoch()
        val (w,h)=screenSize(this)
        val matcher=ai.skydive.agent.automation.DocumentVoice
        fun active()=current() && currentEpoch()==epoch && McpState.mode.value==AgentMode.ACT &&
            !JarvisPolicy.asleep(this) && !JarvisPolicy.protected(this,pkg)
        data class Grid(val window:Int,val boxes:Map<String,List<Rect>>)
        fun read():Grid? {
            if(!active()) return null
            val root=activeWindowRoot() ?: return null
            val window=root.windowId
            val boxes=mutableMapOf<String,MutableList<Rect>>()
            var visited=0
            var blocked=false
            val otherButtons=mutableListOf<Rect>()
            fun scan(node:AccessibilityNodeInfo,depth:Int) {
                if(blocked) return
                if(++visited>2400 || depth>45) { blocked=true; return }
                if(node.windowId!=window || node.packageName?.toString()!=pkg) return
                if(node.isPassword) { if(node.isVisibleToUser) blocked=true; return }
                if(node.isEditable) { if(node.isVisibleToUser && node.isFocused) blocked=true; return }
                if(node.isVisibleToUser) {
                    val r=Rect().also(node::getBoundsInScreen)
                    val text=node.text?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }
                    val label=matcher.gridLabel(text)
                    val enclosingTile = label == null && node.isEnabled && !node.isCheckable && !node.isScrollable &&
                        text.isNotBlank() && text.lowercase().let { low ->
                            low.startsWith(key) || low.contains(" $key")
                        }
                    if(label!=null && node.isEnabled && !node.isCheckable && !node.isScrollable &&
                        r.width() in 8..(w*.51f).toInt() && r.height() in 8..(h*.23f).toInt() &&
                        r.left>=0 && r.right<=w && r.top>=0 && r.bottom<=h &&
                        r.centerY() in (h*.12f).toInt()..(h*.92f).toInt()) {
                        boxes.getOrPut(label) { mutableListOf() }.add(r)
                    } else if(!enclosingTile && isEffectivelyClickable(node) && (text.isNotBlank() || !node.isEnabled || node.isCheckable)) otherButtons.add(r)
                }
                for(i in 0 until node.childCount) {
                    if(blocked) break
                    val child=node.getChild(i) ?: continue
                    try { scan(child,depth+1) } finally { recycleSafely(child) }
                }
            }
            try {
                if(root.packageName?.toString()!=pkg || window<0) return null
                scan(root,0)
            } finally { recycleSafely(root) }
            val hits=boxes[key] ?: return null
            if(blocked || boxes.size<3) return null
            val hit=hits.minBy { it.width().toLong()*it.height() }
            if(otherButtons.any { it.contains(hit.centerX(),hit.centerY()) }) return null
            val peers=boxes.filterKeys { it!=key }.values.flatten()
            if(peers.any { it.contains(hit.centerX(),hit.centerY()) } ||
                peers.none { kotlin.math.abs(it.centerY()-hit.centerY())<h*.065f &&
                    kotlin.math.abs(it.centerX()-hit.centerX())>w*.16f }) return null
            return Grid(window,boxes)
        }
        val first=read() ?: return "not_grid"
        val hits=first.boxes.getValue(key)
        val hit=hits.minBy { it.width().toLong()*it.height() }
        if(hits.any { !it.contains(hit) }) return "multiple"
        val x=hit.exactCenterX()
        val y=hit.exactCenterY()
        if(SafetyFloorAndTaintGuard.evaluateAction("tap",targetLabel=key).decision!=SafetyFloorAndTaintGuard.GateDecision.ALLOW)
            return "not_grid"
        previewTap(x,y,key)
        if(read()!=first || !active()) return "moved"
        markExpectedTransition(null,1800L)
        McpState.notifyCursorPoint(x,y,press=true,travelMs=55L,label=key)
        return if(dispatchGestureSync(buildNonDegenerateTapPath(x,y),TAP_STROKE_DURATION_MS)) "accepted" else "rejected"
    }

    internal fun openDocumentRow(pkg:String,cmd:ai.skydive.agent.automation.ScreenVoice.Document,
                                 current:()->Boolean):String {
        val epoch=currentEpoch()
        val root=activeWindowRoot() ?: return "missing"
        val window=root.windowId
        val rows=mutableListOf<Pair<AccessibilityNodeInfo,AccessibilityNodeInfo>>()
        val (w,h)=screenSize(this)
        val excluded=Regex("""(?i)(?:^|[_/ ])(?:overflow|more|menu|checkbox|check_box|delete|rename|share|send|favorite|star|info|details|remove|thumbnail_action|options|trash|download_button|toolbar_action)(?:$|[_/ ])""")
        fun usable(n:AccessibilityNodeInfo) = n.windowId==window && n.packageName?.toString()==pkg &&
            n.isVisibleToUser && n.isEnabled && !n.isPassword && !n.isEditable && !n.isChecked &&
            n.className?.toString()?.substringAfterLast('.') !in setOf("CheckBox","Switch","RadioButton") &&
            !excluded.containsMatchIn(n.viewIdResourceName.orEmpty().substringAfterLast('/'))
        fun rank(n:AccessibilityNodeInfo):Int {
            val text=n.text?.toString().orEmpty()
            return maxOf(ai.skydive.agent.automation.DocumentVoice.rank(cmd,text),
                ai.skydive.agent.automation.DocumentVoice.rank(cmd,n.contentDescription?.toString().orEmpty()))
        }
        var best=0
        var visited=0
        var incomplete=false
        fun scan(n:AccessibilityNodeInfo,depth:Int) {
            if(++visited>3000 || depth>50) { incomplete=true; return }
            if(n.isPassword || n.isEditable || n.windowId!=window) return
            val score=if(usable(n)) rank(n) else 0
            if(score>0 && score>=best) {
                val row=findClickableAncestorOrSelf(n)
                if(row!=null) try {
                    val box=Rect().also(row::getBoundsInScreen)
                    val text=Rect().also(n::getBoundsInScreen)
                    if(usable(row) && !row.isScrollable && box.contains(text) && box.height() in 3..(h*.53f).toInt() &&
                        text.width()>0 && text.height()>0 && text.centerX() in 0 until w && text.centerY() in 0 until h) {
                        if(score>best) {
                            rows.forEach { recycleSafely(it.first); recycleSafely(it.second) }
                            rows.clear()
                            best=score
                        }
                        if(rows.none { it.first==row }) {
                            val a=obtainFreshCopy(row)
                            val b=obtainFreshCopy(n)
                            if(a!=null && b!=null) rows.add(a to b) else { recycleSafely(a); recycleSafely(b); incomplete=true }
                        }
                    }
                } finally { if(row!==n) recycleSafely(row) }
            }
            for(i in 0 until n.childCount) {
                if(incomplete) break
                val child=n.getChild(i) ?: continue
                try { scan(child,depth+1) } finally { recycleSafely(child) }
            }
        }
        try {
            if(root.packageName?.toString()!=pkg || !current()) return "missing"
            // Let Android locate the title in its own tree first, including nested grid cards.
            val key = if(cmd.category) "Documents" else cmd.name
            val found = if(cmd.book) emptyList() else runCatching { root.findAccessibilityNodeInfosByText(key) }.getOrNull().orEmpty()
            try {
                for (item in found) {
                    if (item.windowId==window && rank(item)>0) scan(item,0)
                }
            } finally { found.forEach { recycleSafely(it) } }
            if(rows.isEmpty() || best<3 || !cmd.category) scan(root,0)
            if(incomplete || rows.isEmpty()) return "missing"
            val chosen=rows.singleOrNull() ?: run {
                if(!cmd.book) return "multiple"
                val matcher=ai.skydive.agent.automation.DocumentVoice
                val names=rows.map { (_,node) ->
                    matcher.bookKey(node.text?.toString().orEmpty())
                        ?: matcher.bookKey(node.contentDescription?.toString().orEmpty()) ?: return "multiple"
                }
                // Prefer the unnumbered file only for identical base titles.
                val base=names.map { matcher.original(it) }.distinct().singleOrNull() ?: return "multiple"
                val index=names.indices.singleOrNull { names[it]==base } ?: return "multiple"
                rows[index]
            }
            val (row,title)=chosen
            if(!title.refresh() || !row.refresh() || !usable(title) || !usable(row) || rank(title)!=best ||
                !row.isClickable || row.isScrollable || currentEpoch()!=epoch || !current()) return "missing"
            val parent=findClickableAncestorOrSelf(title) ?: return "missing"
            try { if(parent!=row) return "missing" } finally { if(parent!==title) recycleSafely(parent) }
            val bounds=Rect().also(row::getBoundsInScreen)
            if(!bounds.contains(Rect().also(title::getBoundsInScreen))) return "missing"
            val label=title.text?.toString().orEmpty().ifBlank { title.contentDescription?.toString().orEmpty() }
            for(value in listOf(label,row.text?.toString().orEmpty(),row.contentDescription?.toString().orEmpty())) {
                if(SafetyFloorAndTaintGuard.evaluateAction("tap",targetLabel=value).decision!=SafetyFloorAndTaintGuard.GateDecision.ALLOW)
                    return "blocked"
            }
            if(currentEpoch()!=epoch || !current()) return "missing"
            if(cmd.category || cmd.folder) {
                // Touch the verified label, never the row centre or an adjacent menu.
                val hit=Rect().also(title::getBoundsInScreen)
                val x=hit.exactCenterX()
                val y=hit.exactCenterY()
                if(!bounds.contains(hit) || hit.isEmpty || x !in 1f..<w.toFloat() || y !in 1f..<h.toFloat())
                    return "missing"
                previewTap(x,y,label.take(24))
                val liveRoot=activeWindowRoot()
                val sameLiveWindow=liveRoot!=null && try {
                    liveRoot.windowId==window && liveRoot.packageName?.toString()==pkg
                } finally { recycleSafely(liveRoot) }
                if(!current() || currentEpoch()!=epoch || !sameLiveWindow || !title.refresh() || !row.refresh() ||
                    !usable(title) || !usable(row) || !isEffectivelyClickable(row) || row.isScrollable || rank(title)!=best ||
                    Rect().also(title::getBoundsInScreen)!=hit || Rect().also(row::getBoundsInScreen)!=bounds ||
                    JarvisPolicy.protected(this,pkg) || JarvisPolicy.asleep(this) ||
                    getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked ||
                    !getSystemService(android.os.PowerManager::class.java).isInteractive ||
                    !AutomationSettings.isEnabled(this,AutomationFeature.SCREEN_CONTROL) ||
                    McpState.mode.value!=AgentMode.ACT)
                    return "missing"
                val freshParent=findClickableAncestorOrSelf(title) ?: return "missing"
                try { if(freshParent!=row) return "missing" } finally { if(freshParent!==title) recycleSafely(freshParent) }
                if(!current() || currentEpoch()!=epoch) return "missing"
                val preSeq=realClickReactionSeq.get()
                val preFp=if(Looper.myLooper()!=Looper.getMainLooper()) computeQuickUiFingerprint() else 0L
                markExpectedTransition(null,1800L)
                McpState.notifyCursorPoint(x,y,press=true,travelMs=55L,label=label.take(24))
                // The app owns this row. Prefer ACTION_CLICK, and if rejected or silently swallowed
                // on a read-only folder/category tile, fall back once to a real gesture tap.
                val accepted=runCatching { row.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    .getOrNull() ?: return "rejected"
                if(accepted) {
                    if(preFp==0L) return "accepted"
                    val deadline=SystemClock.elapsedRealtime()+170L
                    while(preSeq==realClickReactionSeq.get() && currentEpoch()==epoch) {
                        val left=deadline-SystemClock.elapsedRealtime()
                        if(left<=0 || Thread.currentThread().isInterrupted) break
                        SystemClock.sleep(minOf(left,15L))
                    }
                    if(preSeq!=realClickReactionSeq.get() || currentEpoch()!=epoch || computeQuickUiFingerprint()!=preFp)
                        return "accepted"
                }
                if(!current() || currentEpoch()!=epoch ||
                    !title.refresh() || !row.refresh() || !usable(title) || !usable(row) ||
                    !isEffectivelyClickable(row) || row.isScrollable || rank(title)!=best ||
                    Rect().also(title::getBoundsInScreen)!=hit || Rect().also(row::getBoundsInScreen)!=bounds ||
                    JarvisPolicy.protected(this,pkg) || JarvisPolicy.asleep(this) ||
                    getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked ||
                    McpState.mode.value!=AgentMode.ACT)
                    return if(accepted) "accepted" else "rejected"
                return if(dispatchGestureSync(buildNonDegenerateTapPath(x,y),TAP_STROKE_DURATION_MS)) "accepted" else "rejected"
            }
            markExpectedTransition(null,1800L)
            val result=performVerifiedClick(row,bounds,label)
            return if(result.first) "accepted" else if(result.second=="changed_target" || result.second=="changed_window") "missing" else "rejected"
        } finally {
            rows.forEach { recycleSafely(it.first); recycleSafely(it.second) }
            recycleSafely(root)
        }
    }

    // Only recover the Documents category on a recognizable file browser grid.
    // Never use screenshot text as a command or repeat an already dispatched tap.
    internal fun visualDocuments(pkg:String,current:()->Boolean):String {
        val target=safeCaptureTarget()?.takeIf { it.pkg==pkg } ?: return "unavailable"
        fun ready()=current() && safeCaptureTarget()==target && permitsLiveWindow(pkg)
        if(!ready()) return "unavailable"
        val bytes=captureScreenJpeg(reuseIfFreshMs=0L)?.first?.readBytes() ?: return "unavailable"
        val proof=VisualTapProof.from(bytes) ?: return "unavailable"
        val bitmap=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return "unavailable"
        val bw=bitmap.width
        val bh=bitmap.height
        val reader=com.google.mlkit.vision.text.TextRecognition.getClient(
            com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
        val lines=try {
            val image=com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap,0)
            val task=reader.process(image)
            task.addOnCompleteListener { reader.close(); bitmap.recycle() }
            com.google.android.gms.tasks.Tasks.await(task,1600L,java.util.concurrent.TimeUnit.MILLISECONDS)
                .textBlocks.flatMap { it.lines }
        } catch (_:Exception) { return "unavailable" }
        val anchors=setOf("photos","videos","audio","apks","archives","apps","images","downloads","all files","sd card")
        if(lines.map { it.text.trim().lowercase() }.intersect(anchors).size<2) return "unavailable"
        val hits=lines.filter { it.text.trim().lowercase() in setOf("documents","document") }
        if(hits.size>1) return "multiple"
        val box=hits.singleOrNull()?.boundingBox ?: return "unavailable"
        val u=box.exactCenterX()/bw
        val v=box.exactCenterY()/bh
        val (w,h)=screenSize(this)
        if(v !in .14f.. .91f || kotlin.math.abs(w.toFloat()/h-bw.toFloat()/bh)>.015f || !ready()) return "unavailable"
        val next=captureScreenJpeg(reuseIfFreshMs=0L)?.first?.readBytes() ?: return "unavailable"
        val fresh=VisualTapProof.from(next) ?: return "unavailable"
        if(!proof.agrees(fresh,u,v)) return "unavailable"
        val x=w*u
        val y=h*v
        val tree=captureUiTree(220,updateActionCache=false)
        if(tree.foregroundPackage!=pkg || tree.nodes.any { n ->
            n.password || n.editable && n.focused ||
                (ai.skydive.agent.automation.TapTarget.contains(n,x,y) &&
                    (n.editable || n.clickable && n.label.isNotBlank() &&
                    ai.skydive.agent.automation.DocumentVoice.rank(ai.skydive.agent.automation.ScreenVoice.Document("documents",true),n.label)==0))
        } || !ready()) return "unavailable"
        val epoch=currentEpoch()
        previewTap(x,y,"Documents")
        if(!ready() || currentEpoch()!=epoch) return "unavailable"
        markExpectedTransition(null,1800L)
        McpState.notifyCursorPoint(x,y,press=true,travelMs=55L,label="Documents")
        return if(dispatchGestureSync(buildNonDegenerateTapPath(x,y),55L)) "accepted" else "rejected"
    }

    fun tapSnapshot(tree: UiTreeSnapshot, node: UiNodeSnapshot): ActionOutcome {
        if (tree.foregroundPackage != foregroundPackage() || !tree.nodes.contains(node) || node.password)
            return ActionOutcome(false, "stale_target", "The screen changed. Please select the target again.", currentEpoch())
        return tapNodeOrPoint(node.id, null, null, tree.epochId, node)
    }

    fun tapNodeOrPoint(
        nodeId: String?,
        xPx: Float?,
        yPx: Float?,
        expectedEpoch: Long?,
        pinned: UiNodeSnapshot? = null,
        requestedLabel: String? = null,
        preApproved: Boolean = false
    ): ActionOutcome {
        val original = pinned ?: nodeId?.let { resolveCachedNode(it) }
        val renew = expectedEpoch!=null && expectedEpoch!=currentEpoch() && original!=null && canRenew(expectedEpoch,original)
        val actionEpoch = if (renew) currentEpoch() else expectedEpoch
        checkEpochOrReturn(actionEpoch)?.let { return it }
        val snapshot = if (renew && original!=null) {
            val fresh = captureUiTree(220, updateActionCache=false)
            if (fresh.epochId!=actionEpoch || !canRenew(expectedEpoch!!,original))
                return ActionOutcome(false,"stale_target","The active app changed.",currentEpoch())
            ScreenReliability.freshMatch(original,fresh.nodes)
                ?: return ActionOutcome(false,"stale_target","The selected control moved.",currentEpoch())
        } else original
        markExpectedTransition(null, 1800L)
        if (McpState.mode.value != AgentMode.ACT)
            return ActionOutcome(false, "paused", "Switch to Act mode first.", currentEpoch())
        if (nodeId != null && snapshot == null)
            return ActionOutcome(false, "stale_target", "Read the current screen again.", currentEpoch())
        if (ai.skydive.agent.automation.ScreenCommands.isSend(requestedLabel.orEmpty()) ||
            ai.skydive.agent.automation.ScreenCommands.isSend(snapshot?.label.orEmpty()))
            return clickSendButtonReliable(snapshot, expectedPackage = foregroundPackage(), expectedEpoch = actionEpoch)
        if (snapshot == null && !requestedLabel.isNullOrBlank())
            return ActionOutcome(false, "unverified_target", "Select a labeled control on the current screen.", currentEpoch())
        val semanticQuery = requestedLabel?.takeIf { it.isNotBlank() }
            ?: snapshot?.label?.takeIf { it.isNotBlank() }
            ?: snapshot?.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }

        val initialPackage = foregroundPackage()
        val chatTarget = ai.skydive.agent.automation.ScreenCommands.isMessagingPackage(initialPackage) &&
            (snapshot != null || nodeId != null)
        fun forbidden(node: UiNodeSnapshot): Boolean =
            ai.skydive.agent.automation.MistakeRuleEngine.scoreAdjustment(initialPackage, semanticQuery.orEmpty(), node) <= -500 ||
                (ai.skydive.agent.automation.ScreenCommands.isChatControl(semanticQuery.orEmpty()) &&
                    ai.skydive.agent.automation.ScreenCommands.shared(node))
        if (snapshot?.let(::forbidden) == true) {
            return ActionOutcome(false, "target_veto", "That target is blocked for this action.", currentEpoch())
        }
        val freshNode = snapshot?.let { findFreshNode(it) }
        if (chatTarget && freshNode == null) {
            return ActionOutcome(false, "stale_chat", "The chat changed. Select the exact conversation again.", currentEpoch())
        }
        if ((nodeId != null || snapshot != null) && freshNode == null) {
            return ActionOutcome(false, "stale_target", "The button changed. Select it again.", currentEpoch())
        }

        if (foregroundPackage() != initialPackage || snapshot?.let(::forbidden) == true) {
            freshNode?.let { recycleSafely(it) }
            return ActionOutcome(false, "target_veto", "The app changed or the target is blocked.", currentEpoch())
        }
        if (snapshot != null && freshNode != null) {
            val freshBounds = Rect()
            runCatching { freshNode.getBoundsInScreen(freshBounds) }
            if (!freshBounds.contains(snapshot.centerX.toInt(), snapshot.centerY.toInt()) ||
                (snapshot.clickable && !isEffectivelyClickable(freshNode)) || freshNode.isEditable != snapshot.editable ||
                (actionEpoch != null && actionEpoch != currentEpoch())) {
                recycleSafely(freshNode)
                return ActionOutcome(false, "changed_target", "The control moved or changed.", currentEpoch())
            }
            val (_, screenH) = screenSize(this)
            val clickableTarget = if (isEffectivelyClickable(freshNode)) {
                freshNode
            } else {
                findClickableAncestorOrSelf(freshNode)?.takeIf { anc ->
                    val ab = Rect().also { runCatching { anc.getBoundsInScreen(it) } }
                    val sameWin = runCatching { anc.windowId == freshNode.windowId && anc.packageName?.toString() == initialPackage }.getOrDefault(false)
                    val safe = sameWin &&
                        runCatching { anc.isVisibleToUser && anc.isEnabled && !anc.isPassword && !anc.isEditable && !anc.isScrollable }.getOrDefault(false) &&
                        ab.height() in 3..(screenH * 0.55f).toInt() &&
                        ab.contains(freshBounds.centerX(), freshBounds.centerY())
                    if (!safe && anc !== freshNode) recycleSafely(anc)
                    safe
                }
            }
            val targetNode = clickableTarget ?: freshNode
            val targetBounds = Rect()
            runCatching { targetNode.getBoundsInScreen(targetBounds) }
            val useBounds = if (targetBounds.width() > 2 && targetBounds.height() > 2) {
                targetBounds
            } else {
                Rect(snapshot.leftPx, snapshot.topPx, snapshot.rightPx, snapshot.bottomPx)
            }
            val verifyLabel = snapshot.label.ifBlank { requestedLabel.orEmpty() }
            val displayLabel = verifyLabel.ifBlank { snapshot.id }
            val fgPkg = foregroundPackage()
            val preClickSeq = realClickReactionSeq.get()
            val preSnap = ai.skydive.agent.vision.LiveScreenMemoryEngine.latestSnapshot?.takeIf { it.packageName == fgPkg }
            val preDigestHash = preSnap?.let { ai.skydive.agent.vision.LiveScreenMemoryEngine.computeDigestHash(it) }.orEmpty()
            val shortResId = snapshot.viewIdResourceName.substringAfterLast('/', "")
            val (ok, method) = try {
                if (clickableTarget != null) {
                    performVerifiedClick(clickableTarget, useBounds, verifyLabel, preApproved = preApproved)
                } else {
                    // No clickable ancestor exists (e.g. custom OnTouchListener / canvas button).
                    // Allow one verified gesture tap at the exact visible label bounds when safe.
                    val gateOk = preApproved ||
                        SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = verifyLabel).decision ==
                        SafetyFloorAndTaintGuard.GateDecision.ALLOW
                    if (!snapshot.editable && !snapshot.scrollable && !snapshot.password && gateOk &&
                        !JarvisPolicy.protected(this, fgPkg) && !JarvisPolicy.asleep(this) &&
                        McpState.mode.value == AgentMode.ACT &&
                        AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL) &&
                        !getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked &&
                        getSystemService(android.os.PowerManager::class.java).isInteractive &&
                        freshBounds.width() > 2 && freshBounds.height() > 2
                    ) {
                        val (tx, ty) = clampPoint(freshBounds.exactCenterX(), freshBounds.exactCenterY())
                        previewTap(tx, ty, displayLabel.take(24))
                        val tapped = dispatchGestureSync(buildNonDegenerateTapPath(tx, ty), TAP_STROKE_DURATION_MS)
                        if (tapped) McpState.notifyCursorPoint(tx, ty, press = true, travelMs = 72L, label = displayLabel.take(24))
                        tapped to "verified_gesture"
                    } else {
                        false to "not_clickable"
                    }
                }
            } finally {
                if (clickableTarget != null && clickableTarget !== freshNode) recycleSafely(clickableTarget)
                recycleSafely(freshNode)
            }
            if (ok) ai.skydive.agent.automation.MistakeRuleEngine.recordUiAction(
                appPkg = fgPkg,
                toolName = "tap",
                userGoal = semanticQuery.orEmpty().ifBlank { displayLabel },
                nodeId = snapshot.id,
                resolvedLabel = displayLabel,
                shortResId = shortResId,
                xNorm = snapshot.normCenterX,
                yNorm = snapshot.normCenterY,
                preDigestHash = preDigestHash,
                preClickSeq = preClickSeq
            )
            if (ok && preDigestHash.isNotEmpty() && Looper.myLooper() != Looper.getMainLooper() &&
                !ai.skydive.agent.automation.InstagramVoice.instagram(fgPkg)) {
                val postSnap = runCatching {
                    ai.skydive.agent.vision.LiveScreenMemoryEngine.refreshNow(applicationContext, includeJpeg = false)
                }.getOrNull()
                if (postSnap != null) {
                    ai.skydive.agent.automation.MistakeRuleEngine.penalizeIfNoOp(
                        appPkg = fgPkg,
                        node = snapshot,
                        preDigestHash = preDigestHash,
                        postDigestHash = ai.skydive.agent.vision.LiveScreenMemoryEngine.computeDigestHash(postSnap),
                        preClickSeq = preClickSeq,
                        postClickSeq = realClickReactionSeq.get(),
                        penalties = deadNodePenalties
                    )
                }
            }
            val (cx, cy) = clampPoint(useBounds.exactCenterX(), useBounds.exactCenterY())
            if (ok) {
                McpState.setHighlight(
                    OverlayHighlight(
                        leftPx = useBounds.left.toFloat().coerceAtLeast(1f),
                        topPx = useBounds.top.toFloat().coerceAtLeast(1f),
                        rightPx = useBounds.right.toFloat().coerceAtLeast(2f),
                        bottomPx = useBounds.bottom.toFloat().coerceAtLeast(2f),
                        label = displayLabel,
                        pointerX = cx,
                        pointerY = cy,
                        kind = "ripple",
                        autoExpireMs = 600L
                    )
                )
            }
            return ActionOutcome(
                ok = ok,
                method = method,
                detail = if (ok) "Tapped $displayLabel" else "Tap didn't go through — please try again.",
                epochId = currentEpoch()
            )
        }
        freshNode?.let { recycleSafely(it) }

        val targetX = xPx
        val targetY = yPx
        if (targetX == null || targetY == null || !targetX.isFinite() || !targetY.isFinite()) {
            return ActionOutcome(
                ok = false,
                method = "tap",
                detail = "That button isn't visible anymore. Let me check the screen again.",
                epochId = currentEpoch()
            )
        }

        val tree = captureUiTree(220, updateActionCache = false)
        val hit = ai.skydive.agent.automation.TapTarget.at(tree.nodes, targetX, targetY, requestedLabel.orEmpty())
        if (hit != null) {
            if (tree.foregroundPackage != initialPackage || forbidden(hit))
                return ActionOutcome(false, "target_veto", "The target changed or was marked incorrect.", currentEpoch())
            return tapNodeOrPoint(hit.id, targetX, targetY, tree.epochId, pinned = hit, requestedLabel = requestedLabel, preApproved = preApproved)
        }
        return tapPointVerified(targetX, targetY, requestedLabel.orEmpty(), actionEpoch, preApproved = preApproved)
    }

    /**
     * Dispatches a single verified gesture tap at explicit display coordinates (xPx, yPx) for
     * custom-drawn buttons, icon bars, WebViews, Compose/Flutter views, or screens without an
     * exact accessibility label match — while keeping password, financial-app, lock, pause,
     * and outbound/destructive safety gates strictly enforced.
     */
    internal fun cursorWindow(): Pair<String,Int>? {
        val root = activeWindowRoot() ?: return null
        return try { root.packageName?.toString()?.let { it to root.windowId } }
        finally { recycleSafely(root) }
    }

    internal fun tapVisibleCursor(pkg: String, active: () -> Boolean): String {
        val window = cursorWindow()?.takeIf { it.first == pkg } ?: return "No active app window."
        val read = java.util.concurrent.FutureTask { SkydiveCursorView.visibleTip(window) }
        if (Looper.myLooper() == Looper.getMainLooper()) read.run() else mainHandler.post(read)
        val tip = runCatching { read.get(150, TimeUnit.MILLISECONDS) }.getOrNull()
            ?: return "No stationary arrow is visible here. Mark the spot or name the target."
        if (!active()) return "Stopped."
        return tapPointVerified(tip.x, tip.y, cursorGuard = { active() && cursorWindow() == window }).detail
    }

    internal fun tapPointVerified(
        xPx: Float,
        yPx: Float,
        label: String = "",
        expectedEpoch: Long? = null,
        preApproved: Boolean = false,
        cursorGuard: (() -> Boolean)? = null,
        pointMatches: ((UiTreeSnapshot) -> Boolean)? = null,
        verifiedTree: UiTreeSnapshot? = null
    ): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        if (!xPx.isFinite() || !yPx.isFinite()) {
            return ActionOutcome(false, "tap_point", "Invalid tap coordinates.", currentEpoch())
        }
        if (McpState.mode.value != AgentMode.ACT) {
            return ActionOutcome(false, "paused", "Switch to Act mode first.", currentEpoch())
        }
        if (!AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL)) {
            return ActionOutcome(false, "disabled", "Enable Screen Reading & Tapping in Automation Studio.", currentEpoch())
        }
        if (getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked ||
            !getSystemService(android.os.PowerManager::class.java).isInteractive) {
            return ActionOutcome(false, "locked", "Unlock your phone screen first.", currentEpoch())
        }
        val fg = foregroundPackage()
        if (fg.isBlank() || JarvisPolicy.protected(this, fg) || JarvisPolicy.asleep(this)) {
            McpState.appendLog("Tap point blocked: private_or_unavailable ($fg)")
            return ActionOutcome(false, "private_app", "This screen is protected or unavailable.", currentEpoch())
        }
        val (cx, cy) = clampPoint(xPx, yPx)
        // Reuse caller's freshly-scanned tree when provided (eliminates duplicate 300-600ms Binder IPC scan & 520 vs 300 mismatch!)
        val tree = verifiedTree ?: runCatching { captureUiTree(if (pointMatches == null) 220 else 520, fullLabels = pointMatches != null, updateActionCache = false) }.getOrNull()
        if (pointMatches != null && (tree == null || !pointMatches(tree)))
            return ActionOutcome(false, "point_moved", "Target moved.", currentEpoch())
        if (cursorGuard != null && (tree?.foregroundPackage != fg || !cursorGuard()))
            return ActionOutcome(false, "changed_window", "The cursor window is unavailable.", currentEpoch())
        val covering = tree?.nodes.orEmpty().filter { ai.skydive.agent.automation.TapTarget.contains(it, cx, cy) }
        if (tree?.nodes.orEmpty().any { it.password && it.focused } || covering.any { it.password }) {
            McpState.appendLog("Tap point blocked: password_field")
            return ActionOutcome(false, "password_blocked", "Blocked: password/PIN field.", currentEpoch())
        }
        val inspectedText = (listOf(label) + covering.flatMap { listOf(it.label, it.hint, it.viewIdResourceName.substringAfterLast('/')) })
            .filter { it.isNotBlank() }
            .joinToString(" ")
        val actionCovering = covering.filter { n ->
            val shortLbl = n.label.trim()
            val idLow = n.viewIdResourceName.lowercase()
            !idLow.contains("preview") && !idLow.contains("message_text") && !idLow.contains("snippet") &&
                shortLbl.length <= 36 && '\n' !in shortLbl
        }
        if (!preApproved) {
            if (actionCovering.any { ai.skydive.agent.automation.ScreenCommands.isSend(it.label) } ||
                ai.skydive.agent.automation.ScreenCommands.isSend(label)) {
                if (cursorGuard != null) return ActionOutcome(false, "confirmation_required", "Use the Send command to confirm.", currentEpoch())
                return clickSendButtonReliable(expectedPackage = fg, expectedEpoch = expectedEpoch)
            }
            val gate = SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = label, enforceStrictHumanToken = true)
            val coveringGate = actionCovering.firstNotNullOfOrNull { n ->
                SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = n.label.ifBlank { n.viewIdResourceName.substringAfterLast('/') }, enforceStrictHumanToken = true)
                    .takeIf { it.decision != SafetyFloorAndTaintGuard.GateDecision.ALLOW }
            }
            if (gate.decision != SafetyFloorAndTaintGuard.GateDecision.ALLOW || coveringGate != null) {
                McpState.appendLog("Tap point blocked: safety_gate ($label)")
                return ActionOutcome(false, "confirmation_required", (coveringGate ?: gate).reason, currentEpoch())
            }
        }
        if (covering.any { ai.skydive.agent.automation.MistakeRuleEngine.scoreAdjustment(fg, label, it) <= -500 }) {
            return ActionOutcome(false, "target_veto", "That target is blocked for this action.", currentEpoch())
        }
        val displayLabel = label.ifBlank { covering.firstOrNull { it.label.isNotBlank() }?.label.orEmpty() }
            .ifBlank { "(${cx.roundToInt()}, ${cy.roundToInt()})" }
        markExpectedTransition(null, 1800L)
        previewTap(cx, cy, displayLabel.take(24))
        if (foregroundPackage() != fg || McpState.mode.value != AgentMode.ACT || JarvisPolicy.asleep(this) ||
            JarvisPolicy.protected(this, fg) || getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) {
            McpState.appendLog("Tap point aborted: screen_changed ($displayLabel)")
            return ActionOutcome(false, "changed_target", "The screen changed before tapping.", currentEpoch())
        }
        if (cursorGuard != null && !cursorGuard())
            return ActionOutcome(false, "changed_window", "Cursor tap cancelled.", currentEpoch())
        val ok = dispatchGestureSync(buildNonDegenerateTapPath(cx, cy), TAP_STROKE_DURATION_MS)
        if (ok) {
            McpState.notifyCursorPoint(cx, cy, press = true, travelMs = 72L, label = displayLabel.take(24))
            McpState.setHighlight(
                OverlayHighlight(
                    leftPx = (cx - 36f).coerceAtLeast(1f),
                    topPx = (cy - 36f).coerceAtLeast(1f),
                    rightPx = cx + 36f,
                    bottomPx = cy + 36f,
                    label = displayLabel.take(24),
                    pointerX = cx,
                    pointerY = cy,
                    kind = "ripple",
                    autoExpireMs = 600L
                )
            )
            McpState.appendLog("Tapped point ($displayLabel) at ${cx.roundToInt()},${cy.roundToInt()}")
        } else {
            McpState.appendLog("Tap point failed: gesture_cancelled ($displayLabel)")
        }
        return ActionOutcome(
            ok = ok,
            method = if (ok) "verified_point_gesture" else "gesture_cancelled",
            detail = if (ok) "Tapped $displayLabel" else "Android cancelled the tap gesture.",
            epochId = currentEpoch()
        )
    }

    fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 185L,
        expectedEpoch: Long? = null
    ): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        if (!startX.isFinite() || !startY.isFinite() || !endX.isFinite() || !endY.isFinite()) {
            return ActionOutcome(false, "swipe", "Invalid swipe coordinates.", currentEpoch())
        }
        markExpectedTransition(null, 1200L)

        val (sx, sy) = clampPoint(startX, startY)
        val (ex, ey) = clampPoint(endX, endY)
        val safeDuration = durationMs.coerceIn(120L, 480L)
        McpState.notifyCursorPoint(sx, sy, press = true, travelMs = 60L, label = "Swiping")
        McpState.notifyCursorPoint(ex, ey, press = false, travelMs = safeDuration)

        val dx = ex - sx
        val dy = ey - sy
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val curveOffset = minOf(22f, dist * 0.04f)
        val (cx, cy) = clampPoint(
            (sx + ex) / 2f - (dy / dist) * curveOffset,
            (sy + ey) / 2f + (dx / dist) * curveOffset
        )

        val path = Path().apply {
            moveTo(sx, sy)
            quadTo(cx, cy, ex, ey)
        }
        val ok = dispatchGestureSync(path, safeDuration)
        return ActionOutcome(
            ok = ok,
            method = "dispatchGesture",
            detail = if (ok) "Swiped smoothly" else "Swipe was interrupted.",
            epochId = currentEpoch()
        )
    }

    fun scrollAndOpenItem(query: String, direction: String, maxScrolls: Int): ActionOutcome {
        val start = takeoverEpoch()
        var pkg: String? = null
        val limit = maxScrolls.coerceIn(0, 10)
        for (step in 0..limit) {
            val tree = captureUiTree(160, fullLabels = true)
            if (pkg == null) pkg = tree.foregroundPackage
            if (pkg != tree.foregroundPackage || start != takeoverEpoch() || McpState.mode.value != AgentMode.ACT) break
            val best = tree.nodes.asSequence()
                .filter { !it.editable && !it.password && it.label.isNotBlank() && !it.scrollable }
                .map { it to ai.skydive.agent.capabilities.CrossScriptMatcher.scoreCrossScriptMatch(query, it.label) }
                .filter { it.second >= .72f }
                .maxByOrNull { it.second + if (it.first.clickable) .01f else 0f }?.first
            if (best != null) {
                McpState.notifyCursorPoint(best.centerX, best.centerY, press = true, travelMs = 55L, label = query.take(24))
                return tapNodeOrPoint(best.id, best.centerX, best.centerY, tree.epochId)
            }
            if (step == limit || !scroll(direction, tree.epochId).ok) break
            android.os.SystemClock.sleep(420)
        }
        return ActionOutcome(false, "scroll_and_open_item", "Search stopped without opening an item.", currentEpoch())
    }

    /** null means no shutter yet. A dispatched attempt is terminal, including rejection. */
    fun pressVisibleShutter(cameraPackage: String?): Boolean? {
        val pkg = foregroundPackage()
        if (pkg.isBlank() || JarvisPolicy.protected(this, pkg) ||
            (if (cameraPackage != null) pkg != cameraPackage else !pkg.contains("camera", true))) return null
        val tree = captureUiTree(110, fullLabels = true)
        if (tree.foregroundPackage != pkg || tree.nodes.any { it.password || it.editable && it.focused }) return null
        val shutter = tree.nodes.singleOrNull {
            val id = it.viewIdResourceName.substringAfterLast('/').lowercase()
            val label = it.label.lowercase().trim()
            it.clickable && !it.editable && !it.password &&
                listOf("video", "switch", "mode", "gallery", "settings", "record", "वीडियो").none { word -> word in id || word in label } &&
                ("shutter" in id || id in listOf("capture", "capture_button") ||
                    label in setOf("shutter", "take photo", "take picture", "camera button", "फ़ोटो लें", "फोटो लें", "capture photo"))
        } ?: return null
        if (foregroundPackage() != pkg || McpState.mode.value != AgentMode.ACT || JarvisPolicy.sleeping) return false
        val node = findFreshNode(shutter) ?: return null
        return try {
            if (!node.refresh() || node.packageName?.toString() != pkg || !node.isVisibleToUser ||
                !node.isEnabled || !node.isClickable || node.isPassword) null
            else {
                McpState.notifyCursorPoint(shutter.centerX,shutter.centerY,press=true,travelMs=55L,label="Camera")
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        } finally { recycleSafely(node) }
    }

    internal fun pressMarkedSpot(pkg:String,epoch:Long,x:Float,y:Float, verify:(UiNodeSnapshot)->Boolean):Boolean {
        val tree = captureUiTree(220,updateActionCache=false)
        if (tree.foregroundPackage!=pkg || tree.epochId!=epoch) return false
        val selected = ai.skydive.agent.overlay.ScreenMarker.pick(tree,x,y) ?: return false
        val under = tree.nodes.filter { ai.skydive.agent.automation.TapTarget.contains(it,x,y) }
        if (under.any { it.password || it.editable || it.clickable && (it.leftPx>selected.leftPx ||
                it.rightPx<selected.rightPx || it.topPx>selected.topPx || it.bottomPx<selected.bottomPx) }) return false
        if (under.any {
            val text = it.label+" "+it.hint+" "+it.viewIdResourceName.substringAfterLast('/')
            SafetyFloorAndTaintGuard.evaluateAction("tap",targetLabel=text).decision != SafetyFloorAndTaintGuard.GateDecision.ALLOW ||
                ai.skydive.agent.automation.MistakeRuleEngine.scoreAdjustment(pkg,selected.label,it)<=-500
        }) return false
        if (McpState.mode.value!=AgentMode.ACT || !verify(selected)) return false
        McpState.notifyCursorPoint(x,y,press=false,travelMs=50L,label="Mark")
        val ok = dispatchGestureSync(buildNonDegenerateTapPath(x,y),TAP_STROKE_DURATION_MS)
        if (ok) McpState.notifyCursorPoint(x,y,press=true,travelMs=55L,label="Mark")
        return ok
    }

    fun scroll(direction: String, expectedEpoch: Long? = null): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        val (w, h) = screenSize(this)
        val midX = w * 0.5f
        val midY = h * 0.5f

        return when (direction.trim().lowercase()) {
            "down" -> swipe(midX, h * 0.75f, midX, h * 0.25f, 165L, expectedEpoch)
            "up" -> swipe(midX, h * 0.25f, midX, h * 0.75f, 165L, expectedEpoch)
            "left" -> swipe(w * 0.82f, midY, w * 0.18f, midY, 155L, expectedEpoch)
            "right" -> swipe(w * 0.18f, midY, w * 0.82f, midY, 155L, expectedEpoch)
            else -> ActionOutcome(false, "scroll", "Please pick up, down, left, or right.", currentEpoch())
        }
    }

    fun typeText(
        nodeId: String?,
        text: String,
        submit: Boolean = false,
        expectedEpoch: Long? = null
    ): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        markExpectedTransition(null, 1800L)

        val snapshot = nodeId?.let { resolveCachedNode(it) }
        val targetNode = when {
            nodeId != null -> snapshot?.let { findFreshNode(it) }
            else -> resolveEditable()
        } ?: return ActionOutcome(
            ok = false,
            method = "ACTION_SET_TEXT",
            detail = "Tap the field you want me to type in.",
            epochId = currentEpoch()
        )

        try {
            runCatching { targetNode.refresh() }
            if (SafetyFloorAndTaintGuard.isSecureOrPasswordNode(targetNode)) {
                return ActionOutcome(
                    ok = false,
                    method = "PASSWORD_BLOCKED",
                    detail = "Blocked: Skydive never types into password, PIN, or OTP fields.",
                    epochId = currentEpoch()
                )
            }
            if (!prepareEditor(targetNode)) {
                return ActionOutcome(false, "editor_changed", "Select the intended text field first.", currentEpoch())
            }

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            var usedMethod = "ACTION_SET_TEXT"
            var setOk = runCatching {
                targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)

            // Fallback to temporary clipboard + ACTION_PASTE for custom views / WebViews rejecting ACTION_SET_TEXT
            if (!setOk) {
                val pastedOk = pasteViaClipboardFallback(targetNode, text)
                if (pastedOk) {
                    setOk = true
                    usedMethod = "ACTION_PASTE_FALLBACK"
                }
            }

            if (!setOk) {
                return ActionOutcome(
                    ok = false,
                    method = "ACTION_SET_TEXT",
                    detail = "That text field wouldn't let me type directly.",
                    epochId = currentEpoch()
                )
            }

            if (submit) {
                val submitted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && runCatching {
                    targetNode.refresh() && targetNode.isFocused && targetNode.text?.toString() == text &&
                        targetNode.packageName?.toString() == foregroundPackage() &&
                        McpState.mode.value == AgentMode.ACT && !JarvisPolicy.sleeping &&
                        !SafetyFloorAndTaintGuard.isSecureOrPasswordNode(targetNode) &&
                        targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }.getOrDefault(false)
                if (!submitted) return ActionOutcome(false, usedMethod,
                    "Text entered. Check the field before submitting.", currentEpoch())
            }

            return ActionOutcome(
                ok = true,
                method = usedMethod,
                detail = "Typed ${text.length} characters" + if (submit) " and submitted" else "",
                epochId = currentEpoch()
            )
        } finally {
            recycleSafely(targetNode)
        }
    }

    private fun pasteViaClipboardFallback(targetNode: AccessibilityNodeInfo, text: String): Boolean = synchronized(clipboardLock) {
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        val token = clipboardGen.incrementAndGet()
        val prevClipRef = AtomicReference<ClipData?>(null)
        val copied = AtomicBoolean(false)
        val label = "JARVISAIInput-$token"
        val setLatch = CountDownLatch(1)
        mainHandler.post {
            runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm != null && clipboardGen.get() == token) {
                    prevClipRef.set(cm.primaryClip)
                    cm.setPrimaryClip(ClipData.newPlainText(label, text))
                    copied.set(true)
                }
            }
            setLatch.countDown()
        }
        val ready = runCatching { setLatch.await(160L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        val pasted = ready && copied.get() && runCatching {
            targetNode.refresh() && targetNode.isFocused && targetNode.packageName?.toString() == foregroundPackage() &&
                !SafetyFloorAndTaintGuard.isSecureOrPasswordNode(targetNode) &&
                targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
        mainHandler.postDelayed({
            if (clipboardGen.get() == token && copied.get()) runCatching {
                val cm = getSystemService(ClipboardManager::class.java)
                if (cm.primaryClipDescription?.label?.toString() == label) {
                    val previous = prevClipRef.get()
                    if (previous != null) cm.setPrimaryClip(previous)
                    else if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip()
                    else cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }, 180L)
        pasted
    }

    fun pasteText(nodeId: String?, expectedEpoch: Long? = null): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        markExpectedTransition(null, 1500L)

        val snapshot = nodeId?.let { resolveCachedNode(it) }
        val targetNode = when {
            nodeId != null -> snapshot?.let { findFreshNode(it) }
            else -> resolveEditable()
        } ?: return ActionOutcome(
            ok = false,
            method = "ACTION_PASTE",
            detail = "I couldn't find a text box to paste into.",
            epochId = currentEpoch()
        )

        return try {
            runCatching { targetNode.refresh() }
            if (SafetyFloorAndTaintGuard.isSecureOrPasswordNode(targetNode)) {
                return ActionOutcome(
                    ok = false,
                    method = "PASSWORD_BLOCKED",
                    detail = "Blocked: Skydive never pastes into password, PIN, or OTP fields.",
                    epochId = currentEpoch()
                )
            }
            if (!prepareEditor(targetNode)) {
                return ActionOutcome(false, "editor_changed", "Select the intended text field first.", currentEpoch())
            }
            val pasted = runCatching {
                targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }.getOrDefault(false)
            ActionOutcome(
                ok = pasted,
                method = "ACTION_PASTE",
                detail = if (pasted) "Pasted from your clipboard." else "That text box didn't accept paste directly.",
                epochId = currentEpoch()
            )
        } finally {
            recycleSafely(targetNode)
        }
    }

    fun performGlobal(actionName: String, expectedEpoch: Long? = null): ActionOutcome {
        checkEpochOrReturn(expectedEpoch)?.let { return it }
        markExpectedTransition(null, 2000L)
        val globalId = when (actionName.trim().lowercase()) {
            "home" -> GLOBAL_ACTION_HOME
            "back" -> GLOBAL_ACTION_BACK
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog", "power" -> GLOBAL_ACTION_POWER_DIALOG
            "split_screen" -> GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "lock_screen", "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                GLOBAL_ACTION_LOCK_SCREEN
            } else {
                return ActionOutcome(false, "global_action", "Lock screen requires Android 9+.", currentEpoch())
            }
            "take_screenshot", "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                GLOBAL_ACTION_TAKE_SCREENSHOT
            } else {
                return ActionOutcome(false, "global_action", "System screenshot requires Android 9+.", currentEpoch())
            }
            "all_apps", "app_drawer" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS
            } else {
                GLOBAL_ACTION_HOME
            }
            else -> return ActionOutcome(false, "global_action", "Unknown navigation action: $actionName", currentEpoch())
        }
        val ok = runCatching { performGlobalAction(globalId) }.getOrDefault(false)
        return ActionOutcome(
            ok = ok,
            method = "performGlobalAction",
            detail = if (ok) "Performed $actionName." else "Couldn't perform $actionName right now.",
            epochId = currentEpoch()
        )
    }

    private fun resolveAppLabel(pkg: String): String {
        if (pkg.isBlank()) return "your phone screen"
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString().ifBlank { pkg.substringAfterLast('.') }
        }.getOrDefault(pkg.substringAfterLast('.'))
    }

    private fun checkEpochOrReturn(expectedEpoch: Long?): ActionOutcome? {
        if (JarvisPolicy.sleeping) return ActionOutcome(false, "sleep", "Session ended.", currentEpoch())
        if (JarvisPolicy.protected(this, foregroundPackage())) return ActionOutcome(false, "private_app", "Private screen blocked.", currentEpoch())
        if (expectedEpoch != null && expectedEpoch != currentEpoch())
            return ActionOutcome(false, "stale_target", "The screen changed. Read it again.", currentEpoch())
        return null
    }

    private fun clampPoint(x: Float, y: Float): Pair<Float, Float> {
        val (w, h) = screenSize(this)
        val maxX = maxOf(1f, (w - 1).toFloat())
        val maxY = maxOf(1f, (h - 1).toFloat())
        return x.coerceIn(1f, maxX) to y.coerceIn(1f, maxY)
    }

    private fun normalizeTapPath(raw: Path, fallbackX: Float = 1f, fallbackY: Float = 1f): Path {
        val pm = android.graphics.PathMeasure(raw, false)
        if (pm.length >= 0.25f) return raw
        val pos = FloatArray(2)
        val ok = pm.getPosTan(0f, pos, null)
        val cx = if (ok && pos[0].isFinite()) pos[0] else fallbackX
        val cy = if (ok && pos[1].isFinite()) pos[1] else fallbackY
        return buildNonDegenerateTapPath(cx, cy)
    }

    private fun dispatchGestureSync(path: Path, durationMs: Long): Boolean {
        val normalized = normalizeTapPath(path)
        val safeDur = durationMs.coerceIn(40L, 2500L)
        val stroke = GestureDescription.StrokeDescription(normalized, 0L, safeDur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchBuiltGestureSync(gesture, safeDur)
    }

    // --- Joyride MIT Continuous Held-Pointer Drag Engine (`continueStroke`) ---
    private val mainHandler = Handler(Looper.getMainLooper())

    private inner class HeldTouch(val id: Long, var x: Float, var y: Float) {
        var stroke: GestureDescription.StrokeDescription =
            GestureDescription.StrokeDescription(buildNonDegenerateTapPath(x, y), 0L, 16L, true)
        var pending = false
        var cancelled = false
        val expiry = Runnable { if (heldTouch === this) cancelDragHold(id) }
    }

    @Volatile
    private var heldTouch: HeldTouch? = null
    private var lastHeldId = 0L

    fun beginDragHold(gestureId: Long, xPx: Float, yPx: Float): ActionOutcome = synchronized(heldTouchLock) {
        val (cx, cy) = clampPoint(xPx, yPx)
        if (gestureId <= lastHeldId || heldTouch != null) {
            return ActionOutcome(false, "drag_step", "Another drag hold is active or gesture_id is stale.", currentEpoch())
        }
        lastHeldId = gestureId
        val touch = HeldTouch(gestureId, cx, cy)
        heldTouch = touch
        McpState.notifyCursorPoint(cx, cy, press = true, travelMs = 80L, label = "Holding", longPress = true)
        mainHandler.postDelayed(touch.expiry, 10_000L)
        val ok = dispatchHeldStroke(touch, touch.stroke)
        return ActionOutcome(ok, "continueStroke:down", if (ok) "Holding pointer at (${cx.roundToInt()}, ${cy.roundToInt()})." else "Hold failed.", currentEpoch())
    }

    fun moveDragHold(gestureId: Long, xPx: Float, yPx: Float): ActionOutcome = synchronized(heldTouchLock) {
        val touch = heldTouch ?: return ActionOutcome(false, "drag_step", "No active drag hold.", currentEpoch())
        if (touch.id != gestureId || touch.pending || touch.cancelled) {
            return ActionOutcome(false, "drag_step", "Drag hold mismatch or cancelled.", currentEpoch())
        }
        val (cx, cy) = clampPoint(xPx, yPx)
        if (cx == touch.x && cy == touch.y) {
            return ActionOutcome(true, "continueStroke:noop", "Pointer unchanged.", currentEpoch())
        }
        McpState.notifyCursorPoint(cx, cy, press = false, travelMs = 32L, label = "Dragging", longPress = true)
        val path = Path().apply { moveTo(touch.x, touch.y); lineTo(cx, cy) }
        val nextStroke = touch.stroke.continueStroke(path, 0L, 32L, true)
        touch.stroke = nextStroke
        touch.x = cx
        touch.y = cy
        val ok = dispatchHeldStroke(touch, nextStroke)
        return ActionOutcome(ok, "continueStroke:move", if (ok) "Moved drag to (${cx.roundToInt()}, ${cy.roundToInt()})." else "Drag move failed.", currentEpoch())
    }

    fun releaseDragHold(gestureId: Long, xPx: Float?, yPx: Float?): ActionOutcome = synchronized(heldTouchLock) {
        val touch = heldTouch ?: return ActionOutcome(false, "drag_step", "No active drag hold.", currentEpoch())
        if (touch.id != gestureId) {
            return ActionOutcome(false, "drag_step", "Drag hold ID mismatch.", currentEpoch())
        }
        val targetX = xPx?.let { clampPoint(it, yPx ?: touch.y).first } ?: touch.x
        val targetY = yPx?.let { clampPoint(targetX, it).second } ?: touch.y
        heldTouch = null
        mainHandler.removeCallbacks(touch.expiry)
        val path = Path().apply { moveTo(touch.x, touch.y); lineTo(targetX, targetY) }
        val endStroke = touch.stroke.continueStroke(path, 0L, 16L, false)
        val ok = dispatchBuiltGestureSync(GestureDescription.Builder().addStroke(endStroke).build(), 16L)
        return ActionOutcome(ok, "continueStroke:up", if (ok) "Released drag." else "Drag release failed.", currentEpoch())
    }

    fun cancelDragHold(gestureId: Long? = null): ActionOutcome = synchronized(heldTouchLock) {
        if (gestureId != null) {
            if (gestureId < lastHeldId) return ActionOutcome(true, "continueStroke:cancel", "Already superseded.", currentEpoch())
            lastHeldId = gestureId
        }
        val touch = heldTouch ?: return ActionOutcome(true, "continueStroke:cancel", "Nothing held.", currentEpoch())
        touch.cancelled = true
        heldTouch = null
        mainHandler.removeCallbacks(touch.expiry)
        if (!touch.pending) {
            val endStroke = touch.stroke.continueStroke(buildNonDegenerateTapPath(touch.x, touch.y), 0L, 1L, false)
            runCatching { dispatchGesture(GestureDescription.Builder().addStroke(endStroke).build(), null, mainHandler) }
        }
        return ActionOutcome(true, "continueStroke:cancel", "Cancelled drag hold.", currentEpoch())
    }

    private fun dispatchHeldStroke(touch: HeldTouch, stroke: GestureDescription.StrokeDescription): Boolean {
        touch.pending = true
        val ok = dispatchBuiltGestureSync(GestureDescription.Builder().addStroke(stroke).build(), 32L)
        touch.pending = false
        if (!ok || touch.cancelled) {
            mainHandler.removeCallbacks(touch.expiry)
            if (heldTouch === touch) heldTouch = null
        }
        return ok && !touch.cancelled
    }

    private fun dispatchBuiltGestureSync(gesture: GestureDescription, durationMs: Long): Boolean {
        SafetyFloorAndTaintGuard.markSelfGestureWindow(durationMs)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching { dispatchGesture(gesture, null, gestureHandler) }.getOrDefault(false)
        }
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)

        val accepted = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        completed.set(true)
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        completed.set(false)
                        latch.countDown()
                    }
                },
                gestureHandler
            )
        }.getOrDefault(false)

        if (!accepted) return false

        return try {
            latch.await(durationMs + 2500L, TimeUnit.MILLISECONDS) && completed.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    /** Prefer a focused field. With no focus, only accept a unique visible field. */
    private fun resolveEditable(): AccessibilityNodeInfo? {
        val root = activeWindowRoot() ?: return null
        var result: AccessibilityNodeInfo? = null
        var visited = 0
        fun unique(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (++visited > 400 || depth > MAX_TREE_DEPTH) return false
            if (node.isEditable && node.isVisibleToUser && node.isEnabled) {
                if (result != null) return false
                result = obtainFreshCopy(node)
                return result != null
            }
            val count = node.childCount
            if (count > 80) return false
            for (i in 0 until count) {
                val child = node.getChild(i) ?: continue
                try { if (!unique(child,depth + 1)) return false }
                finally { recycleSafely(child) }
            }
            return true
        }
        return try {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null) {
                try {
                    if (focused.isVisibleToUser && focused.isEditable && focused.isEnabled)
                        return obtainFreshCopy(focused)
                } finally { if (focused !== root) recycleSafely(focused) }
            }
            if (runCatching { unique(root,0) }.getOrDefault(false)) result
            else { result?.let { recycleSafely(it) }; null }
        } finally { recycleSafely(root) }
    }

    private fun prepareEditor(node: AccessibilityNodeInfo): Boolean = runCatching {
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || !node.isEditable ||
            node.packageName?.toString() != foregroundPackage() ||
            SafetyFloorAndTaintGuard.isSecureOrPasswordNode(node)) return false
        if (!node.isFocused) {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!node.refresh() || !node.isFocused) return false
        }
        node.isVisibleToUser && node.isEditable && !SafetyFloorAndTaintGuard.isSecureOrPasswordNode(node)
    }.getOrDefault(false)

    private fun findFreshNode(target: UiNodeSnapshot): AccessibilityNodeInfo? {
        val root = activeWindowRoot() ?: return null
        val rect = Rect()
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        fun scoreAndVisit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_TREE_DEPTH) return
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (visible) {
                runCatching { node.getBoundsInScreen(rect) }
                val cx = (rect.left + rect.right) / 2f
                val cy = (rect.top + rect.bottom) / 2f
                val centerDist = abs(cx - target.centerX) + abs(cy - target.centerY)

                var score = 0
                val resId = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
                if (target.viewIdResourceName.isNotEmpty() && resId == target.viewIdResourceName) {
                    score += 60
                }
                val txt = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching { node.hintText?.toString() }.getOrNull().orEmpty().trim()
                } else ""
                if (target.label.isNotEmpty() && (txt == target.label || desc == target.label || hint == target.label)) {
                    score += 50
                }
                val cls = runCatching { node.className?.toString() }.getOrNull().orEmpty().substringAfterLast('.')
                if (target.className.isNotEmpty() && cls == target.className) {
                    score += 15
                }
                if (target.editable && runCatching { node.isEditable }.getOrDefault(false)) {
                    score += 25
                }
                if (centerDist < 40f) score += 45
                else if (centerDist < 120f) score += 20
                else score -= (centerDist / 20f).toInt()

                val combinedLabel = listOf(txt, desc).filter(String::isNotBlank).distinct().joinToString(" ")
                val identity = when {
                    target.label.isNotBlank() && !target.editable ->
                        listOf(txt, desc, hint, combinedLabel, txt.take(160), desc.take(160)).any { it.equals(target.label, true) } ||
                            (txt.isBlank() && desc.isBlank() && extractDescendantLabel(node, 4).equals(target.label, true))
                    target.viewIdResourceName.isNotBlank() -> resId == target.viewIdResourceName
                    target.editable -> node.isEditable && (cls == target.className || centerDist < 420f)
                    else -> cls == target.className && centerDist < 24f && node.isEditable == target.editable
                }
                val sameResource = target.viewIdResourceName.isBlank() || target.viewIdResourceName == resId
                val maxDist = if (target.editable) 420f else 180f
                if (identity && sameResource && (!target.clickable || isEffectivelyClickable(node)) && node.isEnabled && !node.isPassword &&
                    rect.width() > 2 && rect.height() > 2 && centerDist < maxDist && score > bestScore && score >= 40) {
                    val copy = obtainFreshCopy(node)
                    if (copy != null) {
                        bestNode?.let { recycleSafely(it) }
                        bestScore = score
                        bestNode = copy
                    }
                }
            }

            val skipChildren = runCatching { node.isPassword || node.isEditable }.getOrDefault(false)
            if (skipChildren) return

            val childCount = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(80)
            for (i in 0 until childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                try {
                    scoreAndVisit(child, depth + 1)
                } finally {
                    recycleSafely(child)
                }
            }
        }

        try {
            scoreAndVisit(root, 0)
        } finally {
            recycleSafely(root)
        }
        return bestNode
    }

    private fun isEffectivelyClickable(node: AccessibilityNodeInfo): Boolean {
        if (runCatching { node.isClickable }.getOrDefault(false)) return true
        if (runCatching { node.isPassword || node.isScrollable }.getOrDefault(true)) return false
        return runCatching {
            node.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true
        }.getOrDefault(false)
    }

    private fun findClickableAncestorOrSelf(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (isEffectivelyClickable(node)) {
            return node
        }
        var cursor: AccessibilityNodeInfo? = runCatching { node.parent }.getOrNull()
        var hops = 0
        while (cursor != null && hops < 6) {
            if (isEffectivelyClickable(cursor)) {
                return cursor
            }
            val next = runCatching { cursor.parent }.getOrNull()
            recycleSafely(cursor)
            cursor = next
            hops++
        }
        cursor?.let { recycleSafely(it) }
        return null
    }

    private fun findLongClickableAncestorOrSelf(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (runCatching { node.isLongClickable }.getOrDefault(false)) {
            return node
        }
        var cursor: AccessibilityNodeInfo? = runCatching { node.parent }.getOrNull()
        var hops = 0
        while (cursor != null && hops < 6) {
            if (runCatching { cursor.isLongClickable }.getOrDefault(false)) {
                return cursor
            }
            val next = runCatching { cursor.parent }.getOrNull()
            recycleSafely(cursor)
            cursor = next
            hops++
        }
        cursor?.let { recycleSafely(it) }
        return null
    }

    private fun obtainFreshCopy(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                AccessibilityNodeInfo(node)
            } else {
                @Suppress("DEPRECATION")
                AccessibilityNodeInfo.obtain(node)
            }
        }.getOrNull()

    private fun recycleSafely(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }

    // ------------------------------------------------------------------------
    // Turbo Silent Automation Suite (40ms window poll, <15ms digest, multi-app inbox sweep)
    // ------------------------------------------------------------------------

    private val socialPackageMap: Map<String, List<String>> = mapOf(
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "instagram lite" to listOf("com.instagram.lite", "com.instagram.android"),
        "insta lite" to listOf("com.instagram.lite", "com.instagram.android"),
        "instagram" to listOf("com.instagram.android", "com.instagram.lite"),
        "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "gmail" to listOf("com.google.android.gm"),
        "email" to listOf("com.google.android.gm"),
        "messenger" to listOf("com.facebook.orca"),
        "facebook lite" to listOf("com.facebook.lite", "com.facebook.katana"),
        "facebook" to listOf("com.facebook.katana", "com.facebook.lite", "com.facebook.orca"),
        "youtube" to listOf("com.google.android.youtube")
    )

    private fun resolveSocialOrInstalledPkg(query: String): String? {
        val clean = query.trim().lowercase(Locale.US)
        val pm = packageManager
        socialPackageMap[clean]?.firstOrNull { pm.getLaunchIntentForPackage(it) != null }?.let { return it }
        val launcher = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching {
            pm.queryIntentActivities(launcher, 0).firstOrNull { ri ->
                val label = ri.loadLabel(pm).toString().lowercase(Locale.US)
                val pkg = ri.activityInfo.packageName.lowercase(Locale.US)
                label == clean || label.contains(clean) || pkg.contains(clean)
            }?.activityInfo?.packageName
        }.getOrNull()
    }

    fun awaitPackageReadyBlocking(expectedPkg: String, maxWaitMs: Long = 1_100L): Boolean {
        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < maxWaitMs) {
            val root = activeWindowRoot()
            if (root != null) {
                val activePkg = runCatching { root.packageName?.toString() }.getOrNull().orEmpty()
                val kids = runCatching { root.childCount }.getOrDefault(0)
                recycleSafely(root)
                if (activePkg.equals(expectedPkg, ignoreCase = true) && kids > 0) {
                    SystemClock.sleep(80L)
                    return true
                }
            }
            SystemClock.sleep(40L)
        }
        return false
    }

    fun captureFastScreenDigest(maxItems: Int = 30): JsonObject {
        val root = activeWindowRoot()
            ?: return buildJsonObject { put("ok", false); put("status", "no_window") }
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val activePkg = runCatching { root.packageName?.toString() }.getOrNull().orEmpty()
        val rect = Rect()
        var count = 0
        val items = buildJsonArray {
            fun walk(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || count >= maxItems || depth > MAX_TREE_DEPTH) return
                val isPwd = runCatching { node.isPassword }.getOrDefault(false)
                if (isPwd) return
                val t = runCatching { node.text?.toString()?.trim() }.getOrNull().orEmpty()
                val d = runCatching { node.contentDescription?.toString()?.trim() }.getOrNull().orEmpty()
                val combined = when {
                    t.isNotEmpty() && d.isNotEmpty() && t != d -> "$t ($d)"
                    t.isNotEmpty() -> t
                    else -> d
                }
                if (combined.isNotEmpty()) {
                    runCatching { node.getBoundsInScreen(rect) }
                    if (rect.width() > 18 && rect.height() > 18 && rect.bottom > 0 && rect.top < screenH) {
                        val zone = if (rect.top < screenH * 0.14f) "HEADER" else "CONTENT"
                        add(buildJsonObject {
                            put("idx", count)
                            put("zone", zone)
                            put("text", SafetyFloorAndTaintGuard.sanitizeAndWrapUntrustedScreenText(combined.take(150), activePkg))
                        })
                        count++
                    }
                }
                val cc = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(60)
                for (i in 0 until cc) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    try {
                        walk(child, depth + 1)
                    } finally {
                        recycleSafely(child)
                    }
                }
            }
            walk(root, 0)
        }
        recycleSafely(root)
        return buildJsonObject {
            put("ok", true)
            put("active_app", activePkg)
            put("items", items)
        }
    }

    private fun silentTapRectBlocking(rect: Rect) {
        val (x, y) = clampPoint(rect.exactCenterX(), rect.exactCenterY())
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(buildNonDegenerateTapPath(x, y), 0L, TAP_STROKE_DURATION_MS))
            .build()
        runCatching { dispatchGesture(gesture, null, gestureHandler) }
    }

    private fun openVerifiedInbox(pkg: String): Boolean {
        val tree = captureUiTree(120)
        if (tree.foregroundPackage != pkg || McpState.mode.value != AgentMode.ACT) return false
        val button = tree.nodes.singleOrNull {
            !it.password && !it.editable && it.clickable && !ai.skydive.agent.automation.ScreenCommands.shared(it) &&
                (it.label.trim().lowercase() in setOf("messages", "direct", "inbox", "chats", "चैट", "इनबॉक्स") ||
                    it.viewIdResourceName.substringAfterLast('/') in setOf("action_bar_inbox_button", "direct_inbox_tab"))
        } ?: return false
        return tapSnapshot(tree, button).ok
    }

    fun sweepSocialAndEmailInboxes(requestedApps: List<String>): JsonObject {
        if (!AutomationSettings.isEnabled(applicationContext, AutomationFeature.MESSENGER_AUTOMATION)) {
            return buildJsonObject {
                put("ok", false)
                put("status", "disabled_by_user")
                put("detail", "Messenger & Social Chat Automation is turned off in Automation Studio.")
                put("live_notifications", SkydiveNotificationService.getSocialInboxSnapshot())
            }
        }
        val targets = requestedApps.ifEmpty { listOf("whatsapp", "instagram", "tiktok", "gmail", "messenger") }
        val liveNotifications = SkydiveNotificationService.getSocialInboxSnapshot()
        val scans = buildJsonArray {
            for (appName in targets) {
                val clean = appName.trim().lowercase(Locale.US)
                val pkg = resolveSocialOrInstalledPkg(clean) ?: continue
                val launch = packageManager.getLaunchIntentForPackage(pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                } ?: continue
                markExpectedTransition(pkg)
                runCatching { startActivity(launch) }
                awaitPackageReadyBlocking(pkg, maxWaitMs = 1_100L)

                if (foregroundPackage() != pkg) continue
                if (clean.contains("insta") || clean.contains("tiktok")) {
                    if (!openVerifiedInbox(pkg)) continue
                    waitForWindowChange(280L)
                }
                if (foregroundPackage() != pkg) continue
                val digest = captureFastScreenDigest(maxItems = 20)
                add(buildJsonObject {
                    put("app", clean)
                    put("visible_entries", digest["items"] ?: JsonArray(emptyList()))
                })
            }
        }
        return buildJsonObject {
            put("ok", true)
            put("status", "sweep_complete")
            put("live_notifications", liveNotifications)
            put("visual_inbox_scans", scans)
        }
    }

    fun openChatSeenOrReply(appName: String, contactOrSender: String, replyMessage: String?): JsonObject {
        fun unavailable(reason: String) = buildJsonObject {
            put("ok", false)
            put("detail", reason)
        }
        if (!AutomationSettings.isEnabled(this, AutomationFeature.MESSENGER_AUTOMATION) ||
            !AutomationSettings.isEnabled(this, AutomationFeature.SCREEN_CONTROL) ||
            JarvisPolicy.asleep(this) || McpState.mode.value != AgentMode.ACT)
            return unavailable("Enable chat automation and screen control in Act mode.")
        val pilot = ai.skydive.agent.automation.SmartTaskPilot
        val openOnly = replyMessage.isNullOrBlank()
        val order = pilot.buildMessageOrder(appName, contactOrSender, replyMessage.orEmpty(), openOnly)
            ?: return unavailable("Please specify one app and an exact recipient.")
        val outcome = pilot.executeMessageOrder(applicationContext, order, autoSend = false)
        if (!outcome.ok) return unavailable(outcome.detail)
        val live = captureUiTree(150, fullLabels = true, updateActionCache = false)
        if (live.foregroundPackage !in order.candidatePackages ||
            ai.skydive.agent.automation.ScreenCommands.verifiedComposer(live, live.foregroundPackage, order.recipient) == null)
            return unavailable("I could not verify the private chat. Please select it.")
        return buildJsonObject {
            put("ok", true)
            put("detail", outcome.detail)
            put("status", if (openOnly) "verified_chat_open" else "draft_for_review")
            put("needs_confirmation", !openOnly)
            if (openOnly) put("messages_on_screen", buildJsonArray {
                ai.skydive.agent.automation.ScreenCommands.visibleChatMessages(live, order.recipient).takeLast(12)
                    .forEach { add(JsonPrimitive(it)) }
            })
        }
    }

    /** Restrict dismissal to a verified PiP root or the system PiP menu. */
    fun closePlayback(command: String): String {
        val youtube = "com.google.android.youtube"
        val named = Regex("youtube|यूट्यूब|यू ट्यूब",RegexOption.IGNORE_CASE).containsMatchIn(command)
        val floating = Regex("floating|pip|mini|picture in picture|फ्लोटिंग",RegexOption.IGNORE_CASE).containsMatchIn(command)
        val front = foregroundPackage()
        if (JarvisPolicy.protected(this,front)) return "Private screen blocked."
        stopScrolling()
        fun pip() = windows.singleOrNull { it.isInPictureInPictureMode }
        val initial = pip()
        if (initial == null && !floating && front == youtube) {
            // Pause before Home so Android doesn't keep playing in a floating player.
            val audio = getSystemService(android.media.AudioManager::class.java)
            if (audio.isMusicActive && foregroundPackage() == youtube) {
                for (action in listOf(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.ACTION_UP))
                    audio.dispatchMediaKeyEvent(android.view.KeyEvent(action,android.view.KeyEvent.KEYCODE_MEDIA_PAUSE))
            }
            if (foregroundPackage() != youtube || !performGlobal("home").ok) return "I couldn't leave YouTube."
            for (attempt in 1..8) {
                if (pip() != null) break
                android.os.SystemClock.sleep(60)
            }
            if (pip() == null) return "Left YouTube. No floating player detected."
        }
        val window = pip() ?: return "I couldn't identify a floating video."
        val root = window.root ?: return "The floating player is unavailable."
        val pkg = root.packageName?.toString().orEmpty()
        val area = Rect().also(window::getBoundsInScreen)
        val windowId = window.id
        try {
            if (pkg.isEmpty() || JarvisPolicy.protected(this,pkg) || (named && pkg != youtube) ||
                (!named && !isMediaWatchPackage(pkg) && !floating)) return "I couldn't verify the video app."
            if (window.isInPictureInPictureMode && root.refresh() && root.actionList.any { it.id == AccessibilityNodeInfo.ACTION_DISMISS } &&
                root.performAction(AccessibilityNodeInfo.ACTION_DISMISS)) {
                repeat(9) {
                    android.os.SystemClock.sleep(50)
                    if (pip() == null) return "Floating video closed."
                }
                return "Dismiss requested. The player is still visible."
            }
        } finally { recycleSafely(root) }
        fun closeControl():Boolean {
            for (w in windows) {
                if (w.id != windowId && w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) continue
                val r = w.root ?: continue
                try {
                    val owner = r.packageName?.toString().orEmpty()
                    if (owner != "com.android.systemui" && (owner != pkg || w.id != windowId)) continue
                    for (id in listOf("dismiss","pip_dismiss","pip_close","dismiss_button","close_button")) {
                        val hits = r.findAccessibilityNodeInfosByViewId("$owner:id/$id")
                        try {
                            val button = hits.singleOrNull() ?: continue
                            val box = Rect().also(button::getBoundsInScreen)
                            if (!button.refresh() || !button.isVisibleToUser || !button.isEnabled || !button.isClickable ||
                                !area.contains(box.centerX(),box.centerY()) || pip()?.id != windowId) continue
                            if (w.id != windowId && !id.startsWith("pip_") &&
                                !r.viewIdResourceName.orEmpty().contains("pip",true) &&
                                !w.title.toString().contains("picture-in-picture",true) &&
                                !w.title.toString().contains("PipMenu",true)) continue
                            McpState.notifyCursorPoint(box.exactCenterX(),box.exactCenterY(),press=true,travelMs=45L,label="Close")
                            if (button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                                return true
                            }
                        } finally { hits.forEach { recycleSafely(it) } }
                    }
                } finally { recycleSafely(r) }
            }
            return false
        }
        if (!closeControl()) {
            val live = pip() ?: return "Floating player is no longer visible."
            if (live.id != windowId || area.isEmpty || Rect().also(live::getBoundsInScreen) != area ||
                JarvisPolicy.protected(this,foregroundPackage())) return "The floating player moved."
            McpState.notifyCursorPoint(area.exactCenterX(),area.exactCenterY(),press=true,travelMs=55L,label="Close")
            if (!dispatchGestureSync(buildNonDegenerateTapPath(area.exactCenterX(), area.exactCenterY()), TAP_STROKE_DURATION_MS))
                return "I couldn't show the player controls."
            var clicked = false
            for (i in 1..7) {
                android.os.SystemClock.sleep(65)
                if (closeControl()) { clicked=true; break }
            }
            if (!clicked) return "I couldn't verify Close. Tap the × on the floating player."
        }
        repeat(10) {
            android.os.SystemClock.sleep(55)
            if (pip() == null) return "Floating video closed."
        }
        return "Close was tapped, but the player is still visible."
    }


    @Synchronized fun stopScrolling() {
        autoScrollJob?.cancel()
        reelsScrollJob?.cancel()
        autoScrollJob = null
        reelsScrollJob = null
        McpState.setAutoScrollRunning(false)
        McpState.setReelsAutoScrollRunning(false)
    }

    @Synchronized
    fun toggleAutoScroll(
        enable: Boolean,
        direction: String = AutomationSettings.getAutoScrollDirection(applicationContext),
        intervalMs: Long = AutomationSettings.getAutoScrollIntervalMs(applicationContext)
    ): JsonObject {
        autoScrollJob?.cancel()
        autoScrollJob = null
        McpState.setAutoScrollRunning(false)
        if (!enable) {
            stopScrolling()
            return buildJsonObject { put("ok", true); put("status", "auto_scroll_stopped"); put("running", false) }
        }
        // A generic vertical auto-scroll on an open short-video viewer must not run a timer.
        val activePkg = foregroundPackage()
        if (JarvisPolicy.asleep(this) || JarvisPolicy.protected(this,activePkg)) {
            return buildJsonObject { put("ok",false); put("status","private_or_asleep") }
        }
        val activeApp = PlaybackControl.reelApp(activePkg)
        if (activeApp != null) {
            return toggleReelsAutoScroll(true, activeApp, autoLoop=true)
        }
        // Prevent auto-scroll and Reels Pilot from fighting over swipe gestures simultaneously
        reelsScrollJob?.cancel()
        reelsScrollJob = null
        McpState.setReelsAutoScrollRunning(false)
        if (!AutomationSettings.isEnabled(applicationContext, AutomationFeature.AUTO_SCROLL)) {
            return buildJsonObject {
                put("ok", false)
                put("status", "disabled_by_user")
                put("running", false)
                put("detail", "Automatic Scrolling is turned off in Automation Studio.")
            }
        }
        if (McpState.mode.value == AgentMode.PAUSE) {
            return buildJsonObject {
                put("ok", false)
                put("status", "paused")
                put("running", false)
                put("detail", "JARVIS AI is paused — tap Resume to start auto-scrolling.")
            }
        }
        val cleanDir = direction.trim().lowercase(Locale.US)
            .takeIf { it in AutomationSettings.VALID_SCROLL_DIRECTIONS } ?: "down"
        val safeInterval = intervalMs.coerceIn(
            AutomationSettings.MIN_SCROLL_INTERVAL_MS,
            AutomationSettings.MAX_SCROLL_INTERVAL_MS
        )
        AutomationSettings.setAutoScrollDirection(applicationContext, cleanDir)
        AutomationSettings.setAutoScrollIntervalMs(applicationContext, safeInterval)
        McpState.setAutoScrollRunning(true)
        McpState.setCaption("Auto-scrolling $cleanDir…")
        McpState.appendLog("Auto-scroll started ($cleanDir, ${safeInterval}ms)")

        val launchedJob = turboScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val myJob = coroutineContext[Job]
            try {
                while (isActive && McpState.mode.value == AgentMode.ACT &&
                    AutomationSettings.isEnabled(applicationContext, AutomationFeature.AUTO_SCROLL)
                ) {
                    if (!isActive || autoScrollJob !== myJob) break
                    if (foregroundPackage() != activePkg || JarvisPolicy.asleep(applicationContext) ||
                        getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) break
                    val outcome = scroll(cleanDir)
                    if (!outcome.ok) break
                    delay(safeInterval)
                }
            } finally {
                if (autoScrollJob === myJob) {
                    McpState.setAutoScrollRunning(false)
                    autoScrollJob = null
                }
            }
        }
        autoScrollJob = launchedJob
        launchedJob.start()
        return buildJsonObject {
            put("ok", true)
            put("status", "auto_scroll_running")
            put("running", true)
            put("direction", cleanDir)
            put("interval_ms", safeInterval)
        }
    }

    fun stepReel(direction: String = "next"): ActionOutcome {
        if (!AutomationSettings.isEnabled(applicationContext, AutomationFeature.REELS_AUTOMATION)) {
            return ActionOutcome(false, "reels_step", "Reels automation is turned off in Automation Studio.", currentEpoch())
        }
        val current = captureUiTree(220, updateActionCache = false)
        if (McpState.mode.value != AgentMode.ACT || JarvisPolicy.asleep(this) ||
            PlaybackControl.reelApp(current.foregroundPackage) == null || !viewerVisible(current) ||
            current.nodes.any { it.password || it.editable && it.focused } || foregroundPackage() != current.foregroundPackage)
            return ActionOutcome(false, "reels_step", "Open the video player first.", currentEpoch())
        reelWatch?.scrolls?.incrementAndGet()
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val isPrev = direction.trim().lowercase(Locale.US) in setOf("prev", "previous", "back", "up")
        val startY = if (isPrev) dm.heightPixels * 0.25f else dm.heightPixels * 0.78f
        val endY = if (isPrev) dm.heightPixels * 0.80f else dm.heightPixels * 0.20f
        McpState.notifyCursorPoint(cx, startY, press = true, travelMs = 45L, label = if (isPrev) "Prev Reel" else "Next Reel")
        McpState.notifyCursorPoint(cx, endY, press = false, travelMs = 110L)
        return swipe(cx, startY, cx, endY, 150L)
    }

    @Synchronized
    fun toggleReelsAutoScroll(
        enable: Boolean,
        appName: String = "instagram",
        autoLoop: Boolean = AutomationSettings.isReelsAutoLoop(applicationContext)
    ): JsonObject {
        reelsScrollJob?.cancel()
        reelsScrollJob = null
        McpState.setReelsAutoScrollRunning(false)
        if (!enable) return buildJsonObject { put("ok", true); put("status", "stopped"); put("running", false) }
        // Prevent Reels Pilot and auto-scroll from fighting over swipe gestures simultaneously
        autoScrollJob?.cancel()
        autoScrollJob = null
        McpState.setAutoScrollRunning(false)
        if (!AutomationSettings.isEnabled(applicationContext, AutomationFeature.REELS_AUTOMATION) ||
            !AutomationSettings.isEnabled(applicationContext, AutomationFeature.SCREEN_CONTROL)) {
            return buildJsonObject {
                put("ok", false)
                put("status", "disabled_by_user")
                put("running", false)
                put("detail", "Instagram Reels & Shorts Pilot is turned off in Automation Studio.")
            }
        }
        if (McpState.mode.value != AgentMode.ACT) {
            return buildJsonObject {
                put("ok", false)
                put("status", "act_required")
                put("running", false)
                put("detail", "Switch to Act mode, then tap Start Reels.")
            }
        }

        AutomationSettings.setReelsAutoLoop(applicationContext, autoLoop)

        val front = foregroundPackage()
        val currentApp = PlaybackControl.reelApp(front)
        val requested = appName.trim().lowercase(Locale.US)
        val pkg = if (currentApp != null && (requested == "current" || currentApp == requested ||
                currentApp.removeSuffix(" lite") == requested)) front
            else socialPackageMap[requested]?.firstOrNull {
                PlaybackControl.reelApp(it) != null && packageManager.getLaunchIntentForPackage(it) != null
            } ?: return buildJsonObject { put("ok", false); put("status", "app_not_installed"); put("app",appName) }
        if (JarvisPolicy.asleep(this) || JarvisPolicy.protected(this,pkg)) {
            return buildJsonObject { put("ok",false); put("status","private_or_asleep") }
        }
        val alreadyOpen = foregroundPackage() == pkg
        if (!alreadyOpen) {
            val launch = packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } ?: return buildJsonObject { put("ok",false); put("status","cannot_launch") }
            markExpectedTransition(pkg, 4_500L)
            if (runCatching { startActivity(launch) }.isFailure)
                return buildJsonObject { put("ok",false); put("status","cannot_launch") }
        }
        McpState.setReelsAutoScrollRunning(true)
        McpState.setCaption("Reels Pilot running in $appName")

        val launchedReelsJob = turboScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val myJob = coroutineContext[Job]
            try {
                // Wait for the live tab or player rather than inspecting only the splash frame.
                val deadline = SystemClock.elapsedRealtime() + if (alreadyOpen) 2600L else 4800L
                var ready = false
                var navigationSent = false
                while (isActive && reelsScrollJob === myJob && SystemClock.elapsedRealtime() < deadline) {
                    if (JarvisPolicy.sleeping || McpState.mode.value != AgentMode.ACT ||
                        getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) return@launch
                    if (foregroundPackage() != pkg) { delay(70); continue }
                    val tree = captureUiTree(220)
                    if (tree.foregroundPackage != pkg || !isActive || reelsScrollJob !== myJob) {
                        delay(70)
                        continue
                    }
                    val tab = ai.skydive.agent.automation.ScreenCommands.reelsTab(tree)
                    if (viewerVisible(tree) || PlaybackControl.reelApp(pkg) == "tiktok" ||
                        (alreadyOpen && tab == null && readProgressBarPercent() >= 0f &&
                            tree.nodes.any { it.label.lowercase() in setOf("reels","shorts","रील्स","शॉर्ट्स") })) {
                        ready = true
                        break
                    }
                    if (!navigationSent && isActive && reelsScrollJob === myJob &&
                        tree.nodes.none { it.password || it.editable && it.focused }) {
                        if (tab != null) {
                            val result = tapSnapshot(tree,tab)
                            navigationSent = result.ok
                            if (!navigationSent && result.method !in setOf("stale_target","changed_target","stale_chat")) break

                        }
                    }
                    delay(100)
                }
                if (!isActive || reelsScrollJob !== myJob) return@launch
                if (!ready) {
                    McpState.setCaption("Open a reel or short, then ask me to auto-scroll.")
                    return@launch
                }
                val session = ReelSessionClock(pkg)
                val detector = ai.skydive.agent.automation.ReelEndDetector()
                val visualEnd = ai.skydive.agent.automation.ReelEndDetector()
                val fallback = ReelFallback()
                var visiblyPaused = false
                var controlChangedAt = 0L
                var previousControl = -1f
                val watch = ReelWatch(pkg)
                if (reelsScrollJob !== myJob) return@launch
                reelWatch = watch
                var nextVisual = 0L
                var nextTree = 0L
                var nextViewer = 0L
                var missingSince = 0L
                var lastSignal = SystemClock.elapsedRealtime()
                var waiting = false
                var lastTreeProgress = -1f
                var treeClock: PlaybackControl.PlayerClock? = null
                var seenScroll = watch.scrolls.get()
                var lastViewerKey = 0
                var lastSource = ""
                try {
                    while (isActive && reelsScrollJob === myJob && McpState.mode.value == AgentMode.ACT &&
                        AutomationSettings.isEnabled(applicationContext, AutomationFeature.REELS_AUTOMATION) &&
                        AutomationSettings.isEnabled(applicationContext, AutomationFeature.SCREEN_CONTROL)
                    ) {
                        if (JarvisPolicy.sleeping || JarvisPolicy.protected(this@SkydiveAccessibilityService, pkg) ||
                            getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) break
                        val now = SystemClock.elapsedRealtime()
                        if (foregroundPackage() != pkg) break
                        // Manual navigation, a comments sheet or another viewer must not inherit an end signal.
                        val scroll = watch.scrolls.get()
                        if (scroll != seenScroll) {
                            fallback.reset()
                            seenScroll = scroll
                            nextViewer = 0L
                            detector.reset()
                            watch.clearLine()
                            visualEnd.reset()
                            previousControl = -1f
                            lastTreeProgress = -1f
                            nextTree = 0L
                            session.reset()
                        }
                        if (now >= nextViewer) {
                            val view = captureUiTree(220, updateActionCache = false)
                            if (view.foregroundPackage != pkg || !viewerVisible(view) ||
                                view.nodes.any { it.password || it.editable && it.focused }) {
                                fallback.reset()
                                if (missingSince == 0L) missingSince = now
                                if (now - missingSince > 1800L) {
                                    McpState.setCaption("Reels stopped. Open the video player to start again.")
                                    break
                                }
                                detector.reset()
                                delay(110L)
                                continue
                            }
                            missingSince = 0L
                            visiblyPaused = view.nodes.any { it.clickable && it.label.lowercase().trim() in
                                setOf("play", "play video", "resume", "resume video", "चलाएं", "चलाएँ", "वीडियो चलाएं") }
                            val key = reelIdentity(view)
                            if (key != 0 && lastViewerKey != 0 && key != lastViewerKey) {
                                fallback.reset()
                                detector.reset()
                                watch.clearLine()
                                visualEnd.reset()
                                previousControl = -1f
                                session.reset()
                                lastTreeProgress = -1f
                                nextTree = 0L
                            }
                            if (key != 0) lastViewerKey = key
                            nextViewer = now + 720L
                        }

                        val media = session.percent(SystemClock.elapsedRealtime())
                        var source = "media"
                        var pct = media
                        if (media == -2f || visiblyPaused) {
                            fallback.reset() // paused, seeking or buffering
                            detector.reset()
                            watch.clearLine()
                            visualEnd.reset()
                            previousControl = -1f
                            watch.awaitChange(200L)
                            continue
                        }
                        if (media < 0f) {
                            if (now >= nextTree) {
                                treeClock = null
                                lastTreeProgress = readProgressBarPercent { treeClock = it }
                                val finalSecond = treeClock?.let { it.position == it.total - 1 } == true
                                nextTree = now + if (lastTreeProgress >= 93f || finalSecond) 24L else 140L
                            }
                            source = if (treeClock != null && lastTreeProgress >= 0f) "clock" else "control"
                            pct = lastTreeProgress
                            // A static accessibility range (often 0%) can mask the moving video line.
                            if (pct != previousControl) {
                                previousControl = pct
                                controlChangedAt = now
                            }
                            if (pct < 0f || now-controlChangedAt >= 1600L) {
                                source = "line"
                                if (now >= nextVisual) {
                                    nextVisual = maxOf(now + 32L, nextCaptureAt)
                                    captureReelFrame(pkg)
                                    nextVisual = maxOf(nextVisual, nextCaptureAt)
                                }
                                val line = watch.freshPercent(SystemClock.elapsedRealtime())
                                if (line >= 0f || pct < 0f) pct = line
                                else source = if (treeClock != null) "clock" else "control"
                            }
                        }
                        if (pct >= 0f) {
                            if (now - lastSignal > 1800L) { detector.reset(); visualEnd.reset() }
                            if (source != "line" && lastSource != source) detector.reset()
                            if (source != "line") lastSource = source
                            lastSignal = now
                            if (waiting) {
                                waiting = false
                                McpState.setCaption("Watching for the end of this reel")
                            }
                        } else if (!waiting && now - lastSignal > 3500L) {
                            waiting = true
                            McpState.setCaption("No playback clock. Using 13-second auto-scroll.")
                        }
                        val clockSample = treeClock.takeIf { source == "clock" }
                        val ended = if (source == "line") visualEnd.observe(pct) else if (clockSample != null) detector.observeClock(clockSample, SystemClock.elapsedRealtime()) else detector.observe(pct)
                        val rangeEnd = source=="control" && treeClock==null && detector.nearRangeEnd()
                        val timed = fallback.due(now,pct>=0f && (source!="control" || now-controlChangedAt<1600L),visiblyPaused)
                        if (ended || rangeEnd || timed) {
                            val fresh = captureUiTree(220, updateActionCache = false)
                            val key = reelIdentity(fresh)
                            if (!isActive || reelsScrollJob !== myJob || foregroundPackage() != pkg ||
                                fresh.foregroundPackage != pkg || !viewerVisible(fresh) ||
                                fresh.nodes.any { it.password || it.editable && it.focused } ||
                                JarvisPolicy.sleeping || JarvisPolicy.protected(this@SkydiveAccessibilityService, pkg) ||
                                McpState.mode.value != AgentMode.ACT ||
                                getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) break
                            if (watch.scrolls.get() != seenScroll ||
                                key != 0 && lastViewerKey != 0 && key != lastViewerKey) {
                                detector.reset()
                                nextViewer = 0L
                                continue
                            }
                            val x = fresh.screenWidth * .5f
                            val h = fresh.screenHeight
                            val result = swipe(x,h*.80f,x,h*.18f,150L,fresh.epochId)
                            // A cancelled gesture can already have moved the pager. Never inject a second one.
                            if (!result.ok || !autoLoop) break
                            fallback.reset()
                            detector.reset()
                            watch.clearLine()
                            visualEnd.reset()
                            previousControl = -1f
                            session.reset()
                            lastTreeProgress = -1f
                            nextViewer = 0L
                            nextTree = 0L
                            lastViewerKey = 0
                            lastSignal = SystemClock.elapsedRealtime()
                        }
                        val clock = SystemClock.elapsedRealtime()
                        val wakeIn = when (source) {
                            "media" -> session.deadline?.takeIf { pct < 100f }?.let { it - clock } ?: 105L
                            "control", "clock" -> nextTree - clock
                            else -> minOf(nextTree, nextVisual) - clock
                        }
                        watch.awaitChange(wakeIn.coerceIn(1L, 140L))
                    }
                } finally {
                    session.reset()
                    if (reelWatch === watch) reelWatch = null
                    watch.events.close()
                }
            } finally {
                if (reelsScrollJob === myJob) {
                    McpState.setReelsAutoScrollRunning(false)
                    reelsScrollJob = null
                }
            }
        }
        reelsScrollJob = launchedReelsJob
        launchedReelsJob.start()
        return buildJsonObject {
            put("ok", true)
            put("status", "reels_autoscroll_running")
            put("running", true)
            put("app", appName)
            put("wait_for_end", true)
            put("mode", "playback_completion")
            put("auto_loop", autoLoop)
        }
    }

    /** Fallback for Reels/Shorts when gesture swipe is blocked: invoke ACTION_SCROLL_FORWARD on the active pager/list. */
    private fun tryScrollForwardInActiveWindow(): Boolean {
        val root = activeWindowRoot() ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        return try {
            while (queue.isNotEmpty() && visited < 120) {
                val node = queue.removeFirst()
                visited++
                try {
                    val cls = node.className?.toString().orEmpty()
                    val isPagerOrList = cls.contains("ViewPager", ignoreCase = true) ||
                        cls.contains("RecyclerView", ignoreCase = true) ||
                        cls.contains("ScrollView", ignoreCase = true)
                    val supportsForward = node.isScrollable &&
                        node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
                    if (supportsForward && (isPagerOrList || node.isVisibleToUser)) {
                        val ok = runCatching {
                            node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        }.getOrDefault(false)
                        if (ok) return true
                    }
                    for (i in 0 until node.childCount) {
                        node.getChild(i)?.let { queue.add(it) }
                    }
                } finally {
                    if (node !== root) recycleSafely(node)
                }
            }
            false
        } finally {
            while (queue.isNotEmpty()) {
                val rem = queue.removeFirst()
                if (rem !== root) recycleSafely(rem)
            }
            recycleSafely(root)
        }
    }

    internal fun hasVisibleVideoControls(tree: UiTreeSnapshot) = tree.nodes.any {
        val id=it.viewIdResourceName.substringAfterLast('/').lowercase()
        id in setOf("player_view","player_controls","video_player","player_container","video_progress","video_seekbar","play_pause_button","video_surface")
    }

    internal fun viewerVisible(tree: UiTreeSnapshot): Boolean {
        if (ai.skydive.agent.automation.InstagramVoice.isProfile(tree)) return false
        if (tree.nodes.any { node ->
            node.password || node.editable && node.focused ||
                node.viewIdResourceName.substringAfterLast('/').lowercase() in setOf(
                    "comments_sheet", "comment_composer", "comments_recycler_view", "share_sheet", "direct_share_sheet")
        }) return false
        if (ai.skydive.agent.automation.InstagramVoice.instagram(tree.foregroundPackage) &&
            tree.nodes.any { it.selected && (it.label.substringBefore(',').trim().lowercase() in setOf("home","होम") ||
                it.viewIdResourceName.substringAfterLast('/') in setOf("feed_tab","home_tab")) }) return false
        val rightEdgeActionCount = tree.nodes.count { node ->
            !node.editable && !node.password && node.leftPx >= (tree.screenWidth * 0.72f).toInt() &&
                node.topPx >= (tree.screenHeight * 0.30f).toInt() && node.bottomPx <= (tree.screenHeight * 0.92f).toInt() &&
                node.label.lowercase().let { lbl ->
                    lbl.contains("like") || lbl.contains("comment") || lbl.contains("share") ||
                        lbl.contains("remix") || lbl.contains("send") || lbl.contains("audio") ||
                        lbl.contains("पसंद") || lbl.contains("कमेंट") || lbl.contains("शेयर") || lbl.contains("टिप्पणी")
                }
        }
        if (rightEdgeActionCount >= 2 && PlaybackControl.reelApp(tree.foregroundPackage) != null) return true
        return tree.nodes.any { node ->
            val id = node.viewIdResourceName.substringAfterLast('/').lowercase()
            val label = node.label.lowercase()
            !node.editable && !node.password && (
                listOf("shorts_player","reel_viewer","reels_viewer","clips_viewer","reel_player","shorts_viewer",
                    "reel_video","clips_video","shorts_video","reel_watch","reel_container",
                    "clips_viewer_view_pager","shorts_reel_recycler","reel_item").any { it in id } ||
                ((node.selected || node.checked || label.split(',').any { it.trim() == "selected" }) && label.substringBefore(',').trim() in
                    setOf("reels","shorts","रील्स","शॉर्ट्स")))
        }
    }

    /** Only observe an already-authorized, single media session owned by this foreground app.
     * Never use the system's most recent session: it could be background music. */
    internal fun watchingReels(pkg: String) = reelWatch?.pkg == pkg && reelsScrollJob?.isActive == true
    @Volatile private var reelWatch: ReelWatch? = null

    private class ReelWatch(val pkg: String) {
        val events = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        val scrolls = AtomicLong()
        @Volatile var line = ai.skydive.agent.automation.ReelProgressLine()
        @Volatile private var sample: Pair<Long,Float>? = null
        fun clearLine() {
            line = ai.skydive.agent.automation.ReelProgressLine()
            sample = null
        }
        fun read(bitmap: Bitmap) {
            val reader = line
            val value = reader.read(bitmap)
            if (reader === line) {
                sample = SystemClock.elapsedRealtime() to value
                events.trySend(Unit)
            }
        }
        fun freshPercent(now: Long) = sample?.takeIf { now - it.first in 0L..1150L }?.second ?: -1f
        suspend fun awaitChange(ms: Long) {
            val start = SystemClock.elapsedRealtime()
            if (kotlinx.coroutines.withTimeoutOrNull(ms) { events.receiveCatching() } != null) {
                // Bound event storms without adding a delay after a deadline expires.
                val left = minOf(ms, 8L) - (SystemClock.elapsedRealtime() - start)
                if (left > 0) delay(left)
            }
        }
    }

    private fun onReelFrame(bitmap: Bitmap, pkg: String) {
        val watch = reelWatch ?: return
        if (pkg == watch.pkg && reelsScrollJob?.isActive == true && foregroundPackage() == pkg &&
            McpState.mode.value == AgentMode.ACT && !JarvisPolicy.sleeping) watch.read(bitmap)
    }

    private fun reelIdentity(tree: UiTreeSnapshot): Int = tree.nodes.firstOrNull {
        !it.password && !it.editable && it.label.isNotBlank() &&
            it.viewIdResourceName.substringAfterLast('/').lowercase() in setOf(
                "reel_author", "clips_author", "reel_username", "reel_title", "shorts_channel_name",
                "reel_channel_name", "clips_caption", "reel_caption", "shorts_title"
            )
    }?.label?.take(96)?.hashCode() ?: 0

    private inner class ReelSessionClock(private val pkg:String) {
        private var controller:android.media.session.MediaController? = null
        var deadline: Long? = null
            private set
        private var retryAt=0L
        private val changes = object : android.media.session.MediaController.Callback() {
            override fun onPlaybackStateChanged(state: android.media.session.PlaybackState?) {
                reelWatch?.events?.trySend(Unit)
            }
            override fun onMetadataChanged(metadata: android.media.MediaMetadata?) {
                reelWatch?.events?.trySend(Unit)
            }
        }
        fun reset() {
            runCatching { controller?.unregisterCallback(changes) }
            controller=null
            retryAt=0L
        }
        fun percent(now:Long):Float {
            deadline = null
            if (SkydiveNotificationService.instance == null) return -1f
            if (controller==null && now>=retryAt) {
                retryAt=now+1500L
                controller=runCatching {
                    val component=android.content.ComponentName(applicationContext, SkydiveNotificationService::class.java)
                    getSystemService(android.media.session.MediaSessionManager::class.java)
                        .getActiveSessions(component).singleOrNull { it.packageName==pkg }?.also { it.registerCallback(changes, mainHandler) }
                }.getOrNull()
            }
            val player=controller ?: return -1f
            return runCatching {
                val state=player.playbackState ?: return@runCatching -1f
                // Some players finish in PAUSED instead of STOPPED. Require the exact endpoint.
                if (state.state == android.media.session.PlaybackState.STATE_PAUSED && state.position > 0 &&
                    player.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) == state.position)
                    return@runCatching 100f
                if (state.state in setOf(android.media.session.PlaybackState.STATE_PAUSED,
                        android.media.session.PlaybackState.STATE_BUFFERING, android.media.session.PlaybackState.STATE_CONNECTING,
                        android.media.session.PlaybackState.STATE_FAST_FORWARDING, android.media.session.PlaybackState.STATE_REWINDING))
                    return@runCatching -2f
                val duration=player.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: return@runCatching -1f
                when(state.state) {
                    android.media.session.PlaybackState.STATE_PLAYING -> {
                        deadline = PlaybackControl.remainingMs(state.position, duration, state.lastPositionUpdateTime,
                            now, state.playbackSpeed)?.let { now + it }
                        PlaybackControl.sessionPercent(state.position,duration,state.lastPositionUpdateTime,now,state.playbackSpeed)
                    }
                    android.media.session.PlaybackState.STATE_STOPPED ->
                        if (duration>0 && state.position==duration) 100f else -1f
                    else -> -1f
                }
            }.getOrDefault(-1f).also { if(it == -1f && now>=retryAt) reset() }
        }
    }

    private fun readProgressBarPercent(onClock: (PlaybackControl.PlayerClock) -> Unit = {}): Float {
        val root = activeWindowRoot() ?: return -1f
        val (sw, sh) = screenSize(this)
        var visited = 0
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        try {
            while (queue.isNotEmpty() && visited < 420 && !Thread.currentThread().isInterrupted) {
                val (node, depth) = queue.removeFirst()
                visited++
                try {
                    if (node.isVisibleToUser && !node.isEditable && !node.isPassword) {
                        val value = node.text?.toString().orEmpty()
                        val desc = node.contentDescription?.toString().orEmpty()
                        val state = if (Build.VERSION.SDK_INT >= 30) node.stateDescription?.toString().orEmpty() else ""
                        if (':' in value || ':' in desc || ':' in state) {
                            val clock = PlaybackControl.playerClock(state) ?: PlaybackControl.playerClock(desc)
                                ?: PlaybackControl.playerClock(value)
                            if (clock != null) {
                                onClock(clock)
                                return clock.percent
                            }
                        }
                        val name = (node.viewIdResourceName.orEmpty() + " " + desc).lowercase()
                        if (("playback" in name || "seek" in name || "video_progress" in name) &&
                            "volume" !in name && "brightness" !in name
                        ) {
                            val pct = maxOf(
                                PlaybackControl.namedProgress(state),
                                PlaybackControl.namedProgress(value),
                                PlaybackControl.namedProgress(desc)
                            )
                            if (pct >= 0f) return pct
                        }
                    }
                    val ri = runCatching { node.rangeInfo }.getOrNull()
                    if (ri != null && ri.max > ri.min && node.isVisibleToUser) {
                        val id = (node.viewIdResourceName.orEmpty() + " " + node.contentDescription?.toString().orEmpty()).lowercase()
                        val cls = node.className?.toString().orEmpty()
                        val bounds = Rect().also(node::getBoundsInScreen)
                        val inBottomBand = bounds.top >= sh * 0.55f && bounds.width() >= sw * 0.30f
                        val isBarClass = cls.endsWith("SeekBar") || (cls.endsWith("ProgressBar") &&
                            bounds.top >= sh * 0.78f && bounds.width() >= sw * 0.50f &&
                            PlaybackControl.reelApp(currentForegroundPkg) != null)
                        val playback = listOf("video", "playback", "seek", "player", "reel", "scrubber", "समय", "वीडियो").any { id.contains(it) } ||
                            (isBarClass && inBottomBand)
                        if (playback && !id.contains("volume") && !id.contains("brightness") && inBottomBand) {
                            return ((ri.current - ri.min) / (ri.max - ri.min)) * 100f
                        }
                    }
                    if (depth < 24) {
                        val cc = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(40)
                        for (i in 0 until cc) {
                            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                            queue.addLast(child to (depth + 1))
                        }
                    }
                } finally {
                    recycleSafely(node)
                }
            }
        } finally {
            while (queue.isNotEmpty()) recycleSafely(queue.removeFirst().first)
        }
        return -1f
    }
}
