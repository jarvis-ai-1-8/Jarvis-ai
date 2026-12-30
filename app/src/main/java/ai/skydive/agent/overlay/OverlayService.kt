package ai.skydive.agent.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import ai.skydive.agent.VoiceLaunch
import ai.skydive.agent.MainActivity
import ai.skydive.agent.R
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.capabilities.ImageToolsHub
import ai.skydive.agent.capabilities.SystemSettingsHub
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.OverlayBadge
import ai.skydive.agent.service.OverlayHighlight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Feather-light Dual-layer SYSTEM_ALERT_WINDOW Foreground Service (START_STICKY):
 * - Layer 1 (touch-passthrough): HighlightCanvasView with smooth ValueAnimator pulsing halo
 *   & expanding tap ripple (auto-cancelled immediately on clear/detach -> zero idle battery drain).
 * - Layer 2 (touchable): Draggable Floating HUD Pill with 1-tap Stop/Resume AND an expandable
 *   Quick Action Drawer (`Ask`, `OCR`, `Skip`, `Torch`) usable directly on top of ANY app!
 */
class OverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "jarvis_overlay_silent_v4"
        private const val NOTIFICATION_ID = 4102
        private const val DRAG_SLOP_PX = 12f
        @Volatile private var running = false
        fun ensureStarted(context: Context) {
            if (!running) start(context)
        }

        fun start(context: Context) {
            if (ai.skydive.agent.core.JarvisPolicy.asleep(context)) return
            if (!Settings.canDrawOverlays(context)) return
            if (!AutomationSettings.isEnabled(context, AutomationFeature.FLOATING_OVERLAY_HUD)) return
            val intent = Intent(context.applicationContext, OverlayService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(Intent(context.applicationContext, OverlayService::class.java))
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var highlightView: HighlightCanvasView? = null
    private var cursorView: SkydiveCursorView? = null
    private var holoView: HoloGlassOverlayView? = null
    private var holoParams: WindowManager.LayoutParams? = null
    private var rootDock: LinearLayout? = null
    private var jarvisRobotView: JarvisRobotView? = null
    private var drawerRow: LinearLayout? = null
    private var toastLabel: TextView? = null
    private var drawerPauseChip: TextView? = null
    private var drawerReelsChip: TextView? = null
    private var drawerScrollChip: TextView? = null
    private var drawerCharChip: TextView? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var layersAttached = false
    private var drawerExpanded = false
    private var toastJob: Job? = null
    private var snapAnimator: ValueAnimator? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (ai.skydive.agent.core.JarvisPolicy.asleep(this)) { stopSelf(); return START_NOT_STICKY }
        if (!Settings.canDrawOverlays(this)) {
            McpState.appendLog("Floating Helper paused until overlay permission is granted")
            detachLayersSafely()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!AutomationSettings.isEnabled(this, AutomationFeature.FLOATING_OVERLAY_HUD)) {
            McpState.appendLog("Floating Winged Visor HUD turned off in Automation Studio")
            detachLayersSafely()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!promoteToForeground()) {
            detachLayersSafely()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!layersAttached) {
            attachLayersSafely()
            observeState()
        }
        running = layersAttached
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        scope.cancel()
        detachLayersSafely()
        super.onDestroy()
    }

    private var observeJobs: MutableList<Job> = ArrayList()

    private fun observeState() {
        observeJobs.forEach { it.cancel() }
        observeJobs.clear()
        observeJobs += scope.launch { McpState.brainLive.collectLatest { jarvisRobotView?.invalidate() } }
        val suppressOverlay = combine(McpState.appInForeground, McpState.inPipMode) { inApp, inPip ->
            inApp || inPip
        }
        observeJobs += scope.launch {
            combine(McpState.highlight, suppressOverlay) { target, suppressed ->
                if (suppressed) null else target
            }.collectLatest { visibleTarget ->
                highlightView?.let { hv ->
                    hv.updateTarget(visibleTarget)
                    val show = visibleTarget != null
                    hv.visibility = if (show) View.VISIBLE else View.GONE
                    hv.alpha = if (show) 1f else 0f
                    highlightParams?.let { hp ->
                        hp.alpha = if (show) layerOpacity else 0f
                        if (hv.isAttachedToWindow) runCatching { windowManager?.updateViewLayout(hv, hp) }
                    }
                }
            }
        }
        observeJobs += scope.launch {
            combine(
                ai.skydive.agent.ui.companionStatus,
                McpState.taskProgress,
                suppressOverlay
            ) { status, explicitProgress, suppressed ->
                when {
                    suppressed -> null
                    explicitProgress != null -> explicitProgress.percent to explicitProgress.label
                    status?.isDeepTask == true && status.percent != null -> status.percent to status.label
                    else -> null
                }
            }.collectLatest { pair ->
                jarvisRobotView?.setProgressPercent(pair?.first, pair?.second.orEmpty())
            }
        }
        observeJobs += scope.launch {
            McpState.cursorEvents.collect { ev ->
                // Prefer AccessibilityService's native TYPE_ACCESSIBILITY_OVERLAY cursor (zero double-arrows)
                if (SkydiveAccessibilityService.isCursorOverlayAttached) {
                    cursorView?.hideNow()
                    cursorView?.visibility = View.GONE
                    cursorView?.alpha = 0f
                    return@collect
                }
                if (!McpState.appInForeground.value || McpState.inPipMode.value) {
                    cursorView?.let { cv ->
                        if (cv.visibility != View.VISIBLE) cv.visibility = View.VISIBLE
                        cv.alpha = 1f
                        cv.point(ev.xPx, ev.yPx, ev.press, ev.travelMs, ev.label, ev.longPress)
                    }
                }
            }
        }
        observeJobs += scope.launch {
            McpState.cursorClearSignal.collectLatest {
                cursorView?.hideNow()
            }
        }
        observeJobs += scope.launch {
            combine(McpState.holoDossier, suppressOverlay) { dossier, suppressed ->
                if (suppressed) null else dossier
            }.collectLatest { visibleDossier ->
                updateHoloOverlay(visibleDossier)
            }
        }
        observeJobs += scope.launch {
            combine(
                McpState.mode,
                McpState.orbState,
                McpState.micRmsDb,
                McpState.speakAmplitude
            ) { mode, orb, rms, speakAmp ->
                arrayOf<Any>(mode, orb, rms, speakAmp)
            }.collectLatest { vals ->
                val mode = vals[0] as AgentMode
                val orb = vals[1] as ai.skydive.agent.service.VoiceOrbState
                val rms = vals[2] as Float
                val speakAmp = vals[3] as Float
                jarvisRobotView?.updateState(mode, orb, rms, speakAmp)
                updatePillAppearance(mode)
            }
        }
        observeJobs += scope.launch {
            McpState.jarvisCharacter.collectLatest { charId ->
                jarvisRobotView?.setCharacter(charId)
                val label = AgentPrefs.JARVIS_CHARACTERS.firstOrNull { it.first == charId }?.second ?: "AURA 3D"
                drawerCharChip?.text = label
            }
        }
        observeJobs += scope.launch {
            McpState.reelsAutoScrollRunning.collectLatest { running ->
                drawerReelsChip?.text = if (running) "Stop" else "Reels"
                drawerReelsChip?.setTextColor(Color.parseColor(if (running) "#7DD8AF" else "#DFE6ED"))
            }
        }
        observeJobs += scope.launch {
            McpState.autoScrollRunning.collectLatest { running ->
                drawerScrollChip?.text = if (running) "Stop" else "Scroll"
                drawerScrollChip?.setTextColor(Color.parseColor(if (running) "#7DD8AF" else "#DFE6ED"))
            }
        }
        observeJobs += scope.launch {
            combine(McpState.colorPalette, McpState.fontPreset) { pal, font ->
                pal to font
            }.collectLatest { (pal, font) ->
                holoView?.applyVisualStyle(pal, font)
            }
        }
        observeJobs += scope.launch {
            suppressOverlay.collectLatest { suppressed ->
                updateOverlayVisibility(suppressed)
            }
        }
    }

    private var highlightParams: WindowManager.LayoutParams? = null

    private var statusJob: Job? = null
    private var statusLabel: TextView? = null

    private fun attachStatus(robot: View, wm: WindowManager, type: Int) {
        // Deep-task progress percentage is now drawn directly INSIDE JarvisRobotView's circular visor/mouth.
        // Zero detached oval pills floating outside the companion!
    }

    private var floatingBrief: FloatingBrief? = null

    private fun updateHoloOverlay(value: HoloDossier?) {
        val loading = value?.brief?.presentable == false
        val adaptive = value?.brief?.takeIf { it.presentable }
        if (adaptive == null) {
            floatingBrief?.close()
            floatingBrief = null
        } else {
            val manager = windowManager ?: return
            if (floatingBrief == null) floatingBrief = runCatching { FloatingBrief(this,manager) }.getOrNull()
            floatingBrief?.show(adaptive)
        }
        val dossier = if (loading || (adaptive != null && floatingBrief != null)) null else value
        val hv = holoView ?: return
        val hp = holoParams ?: return
        val wm = windowManager ?: return
        if (dossier == null) {
            hv.setDossier(null)
            hv.visibility = View.GONE
            hp.alpha = 0f
            hp.flags = hp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                hp.flags = hp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                hp.blurBehindRadius = 0
            }
            if (hv.isAttachedToWindow) runCatching { wm.updateViewLayout(hv, hp) }
        } else {
            hp.alpha = layerOpacity
            // Keep full-screen HUD permanently touch-passthrough so injected taps/gestures never get intercepted.
            hp.flags = hp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            // Pure transparent overlay: avoid blur-behind doubling text over underlying cards
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                hp.flags = hp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                hp.blurBehindRadius = 0
            }
            hv.visibility = View.VISIBLE
            hv.setDossier(dossier)
            if (hv.isAttachedToWindow) runCatching { wm.updateViewLayout(hv, hp) }
        }
    }

    // Android combines the opacity of overlapping application windows, even
    // when their canvases are transparent. Share the touch budget across all three.
    private val layerOpacity: Float by lazy {
        if(Build.VERSION.SDK_INT < Build.VERSION_CODES.S) 1f else {
            val limit=getSystemService(android.hardware.input.InputManager::class.java)
                .maximumObscuringOpacityForTouch.coerceIn(0f,1f)
            (1.0-Math.cbrt(1.0-limit*.98)).toFloat()
        }
    }
    private fun updateOverlayVisibility(appInForeground: Boolean) {
        val wm = windowManager
        val vis = if (appInForeground) View.GONE else View.VISIBLE
        val targetAlpha = if (appInForeground) 0f else 1f
        rootDock?.let { dock ->
            dock.visibility = vis
            dock.alpha = targetAlpha
            pillParams?.let { p ->
                p.alpha = targetAlpha
                p.flags = if (appInForeground) {
                    p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                } else {
                    p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                }
                if (wm != null && dock.isAttachedToWindow) {
                    runCatching { wm.updateViewLayout(dock, p) }
                }
            }
        }
        highlightView?.let { hv ->
            hv.visibility = vis
            hv.alpha = targetAlpha
            highlightParams?.let { hp ->
                hp.alpha = targetAlpha * layerOpacity
                if (wm != null && hv.isAttachedToWindow) {
                    runCatching { wm.updateViewLayout(hv, hp) }
                }
            }
        }
        cursorView?.visibility = vis
        if (appInForeground) {
            ScreenMarker.clear()
            setDrawerExpanded(false)
            highlightView?.updateTarget(null)
            cursorView?.hideNow()
            updateHoloOverlay(null)
            jarvisRobotView?.setAnimationActive(false)
        } else {
            jarvisRobotView?.setAnimationActive(true)
            updateHoloOverlay(McpState.holoDossier.value)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ScreenMarker.clear()
        floatingBrief?.fit()
        clampPillToScreen()
        highlightView?.postInvalidate()
    }

    private fun clampPillToScreen() {
        val wm = windowManager ?: return
        val container = rootDock ?: return
        val params = pillParams ?: return
        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(this)
        val maxX = maxOf(0, screenW - maxOf(container.width, dpToPx(110f).toInt()))
        val maxY = maxOf(0, screenH - maxOf(container.height, dpToPx(48f).toInt()))
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
        runCatching { wm.updateViewLayout(container, params) }
    }

    private fun setDrawerExpanded(expanded: Boolean) {
        drawerExpanded = expanded
        drawerRow?.visibility = if (expanded) View.VISIBLE else View.GONE
    }

    private fun showFloatingToast(message: String) {
        val tv = toastLabel ?: return
        toastJob?.cancel()
        tv.text = message
        tv.visibility = View.VISIBLE
        toastJob = scope.launch {
            delay(2600L)
            tv.visibility = View.GONE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachLayersSafely() {
        val wm = windowManager ?: return
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val layer1View = HighlightCanvasView(this)
        val layer1Params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            alpha = layerOpacity
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val l1Added = runCatching {
            wm.addView(layer1View, layer1Params)
            true
        }.getOrDefault(false)

        if (!l1Added) {
            stopSelf()
            return
        }
        highlightView = layer1View
        highlightParams = layer1Params

        // Layer 1B: Iron-Man Transparent Holographic Glassmorph HUD (only touchable when dossier is open & unpinned!)
        val layer1bHolo = HoloGlassOverlayView(this).apply {
            visibility = View.GONE
            onClose = { McpState.clearHoloDossier() }
            onStopExplanation = { McpState.stopAllSpeechAndHud() }
            onTogglePinClickThrough = { _ ->
                holoParams?.let { hp ->
                    // Permanent touch passthrough on full-screen HUD overlay windows (0x10).
                    hp.flags = hp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    if (isAttachedToWindow) runCatching { wm.updateViewLayout(this, hp) }
                }
            }
            onBeatChanged = { _, _ ->
                // Pure Gemmy expression-system-only mode: no persistent overlay captions when apps/briefs open!
                jarvisRobotView?.triggerMood("happy", 900L)
            }
            onSpeakBeat = { sayText ->
                McpState.speakFastOnly(sayText)
            }
        }
        val layer1bParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            alpha = layerOpacity
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (runCatching { wm.addView(layer1bHolo, layer1bParams); true }.getOrDefault(false)) {
            holoView = layer1bHolo
            holoParams = layer1bParams
        }

        // Layer 1C: Joyride-style zero-wait GPU Cyan cursor (100ms glide + overshoot squash + 310ms burst)
        val layer1cCursor = SkydiveCursorView(this)
        val layer1cParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            alpha = layerOpacity
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (runCatching { wm.addView(layer1cCursor, layer1cParams); true }.getOrDefault(false)) {
            cursorView = layer1cCursor
        }

        // Larger 118dp free-floating 3D Gemmy-style Buddy companion (expression-system-only, zero dark slab!)
        val robotView = JarvisRobotView(this).apply {
            minimalFloating = false
            setShowStatusJewel(false)
            setBackgroundColor(Color.TRANSPARENT)
            filterTouchesWhenObscured = true
            layoutParams = LinearLayout.LayoutParams(dpToPx(118f).toInt(), dpToPx(118f).toInt())
        }

        // Expandable 2-row Quick-Action Drawer aligned with Winged-Visor Midnight Sapphire glass + Ice Rim
        val drawerBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(18f)
            setColor(Color.parseColor("#F31B232C"))
            setStroke(dpToPx(1f).toInt().coerceAtLeast(1), Color.parseColor("#36D4E1EB"))
        }
        val drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            background = drawerBg
            elevation = dpToPx(8f)
            visibility = View.GONE
            setPadding(dpToPx(8f).toInt(), dpToPx(5f).toInt(), dpToPx(8f).toInt(), dpToPx(5f).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(4f).toInt()
            }
        }

        fun makeDivider(): View = View(this).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(dpToPx(1f).toInt().coerceAtLeast(1), dpToPx(15f).toInt())
        }

        fun makeRow(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeActionChip(title: String, tintHex: String, onClick: () -> Unit): TextView =
            TextView(this).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(Color.parseColor(tintHex))
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                minHeight = dpToPx(40f).toInt()
                gravity = Gravity.CENTER
                setPadding(dpToPx(7.5f).toInt(), dpToPx(6f).toInt(), dpToPx(7.5f).toInt(), dpToPx(6f).toInt())
                setOnClickListener {
                    setDrawerExpanded(false)
                    onClick()
                }
            }

        val talkChip = makeActionChip("Voice", "#9CCDEA") {
            if (!McpState.toggleVoiceFromOverlay()) {
                onQuickAskClicked()
            }
        }
        val markChip = makeActionChip("↗ Mark", "#78E7FF") {
            ScreenMarker.start(this@OverlayService, scope, ::showFloatingToast)
        }
        val ocrChip = makeActionChip("OCR", "#DFE6ED") { onQuickOcrClicked() }
        val skipChip = makeActionChip("Skip", "#DFE6ED") { onQuickSkipClicked() }
        val torchChip = makeActionChip("Torch", "#DFE6ED") { onQuickTorchClicked() }

        val topRow = makeRow().apply {
            addView(markChip)
            addView(makeDivider())
            addView(talkChip)
            addView(makeDivider())
            addView(ocrChip)
            addView(makeDivider())
            addView(skipChip)
            addView(makeDivider())
            addView(torchChip)
        }

        val hRule = View(this).apply {
            setBackgroundColor(Color.parseColor("#26BAE6FD"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpToPx(1f).toInt().coerceAtLeast(1)
            ).apply {
                setMargins(dpToPx(4f).toInt(), dpToPx(2f).toInt(), dpToPx(4f).toInt(), dpToPx(2f).toInt())
            }
        }

        val reelsChip = makeActionChip("Reels", "#DFE6ED") { onQuickReelsToggleClicked() }
        val scrollChip = makeActionChip("Scroll", "#DFE6ED") { onQuickScrollToggleClicked() }
        val pauseChip = makeActionChip("Pause", "#DFE6ED") { onPillClicked() }
        val appChip = makeActionChip("App", "#DFE6ED") { onOpenAppClicked() }
        val quitChip = makeActionChip("Quit", "#F49C9C") {
            val rv = jarvisRobotView
            if (rv != null && rv.isAttachedToWindow) {
                rv.playQuitAnimation {
                    ai.skydive.agent.core.JarvisPolicy.exit(applicationContext)
                }
            } else {
                ai.skydive.agent.core.JarvisPolicy.exit(applicationContext)
            }
        }

        val bottomRow = makeRow().apply {
            addView(reelsChip)
            addView(makeDivider())
            addView(scrollChip)
            addView(makeDivider())
            addView(pauseChip)
            addView(makeDivider())
            addView(appChip)
            addView(makeDivider())
            addView(quitChip)
        }

        fun cycleCharacter(delta: Int) {
            val list = AgentPrefs.JARVIS_CHARACTERS
            if (list.isEmpty()) return
            val cur = AgentPrefs.getJarvisCharacter(applicationContext)
            val idx = list.indexOfFirst { it.first == cur }.coerceAtLeast(0)
            val next = list[(idx + delta + list.size) % list.size]
            AgentPrefs.setJarvisCharacter(applicationContext, next.first)
            McpState.setJarvisCharacter(next.first)
            drawerCharChip?.text = next.second
            jarvisRobotView?.switchCharacterSmooth(next.first, next.second)
        }

        val prevCharBtn = makeActionChip("‹", "#9CCDEA") { cycleCharacter(-1) }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(dpToPx(12f).toInt(), dpToPx(2f).toInt(), dpToPx(10f).toInt(), dpToPx(2f).toInt())
        }
        val charNameLabel = TextView(this).apply {
            val cur = AgentPrefs.JARVIS_CHARACTERS.firstOrNull { it.first == McpState.jarvisCharacter.value }?.second ?: "AURA 3D"
            text = cur
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#E0F2FE"))
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.CENTER
            minWidth = dpToPx(86f).toInt()
            setPadding(dpToPx(4f).toInt(), dpToPx(4f).toInt(), dpToPx(4f).toInt(), dpToPx(4f).toInt())
            setOnClickListener {
                cycleCharacter(1)
            }
        }
        val nextCharBtn = makeActionChip("›", "#9CCDEA") { cycleCharacter(1) }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(dpToPx(10f).toInt(), dpToPx(2f).toInt(), dpToPx(12f).toInt(), dpToPx(2f).toInt())
        }
        // Keep drawer open when tapping prev/next arrows so user can browse smoothly!
        prevCharBtn.setOnClickListener { cycleCharacter(-1) }
        nextCharBtn.setOnClickListener { cycleCharacter(1) }

        val charRow = makeRow().apply {
            gravity = Gravity.CENTER
            addView(prevCharBtn)
            addView(charNameLabel)
            addView(nextCharBtn)
        }
        val hRuleTop = View(this).apply {
            setBackgroundColor(Color.parseColor("#26BAE6FD"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpToPx(1f).toInt().coerceAtLeast(1)
            ).apply {
                setMargins(dpToPx(4f).toInt(), dpToPx(2f).toInt(), dpToPx(4f).toInt(), dpToPx(2f).toInt())
            }
        }

        drawer.addView(charRow)
        drawer.addView(hRuleTop)
        drawer.addView(topRow)
        drawer.addView(hRule)
        drawer.addView(bottomRow)

        val toastBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(14f)
            setColor(Color.parseColor("#F31B232C"))
            setStroke(dpToPx(1f).toInt().coerceAtLeast(1), Color.parseColor("#55BAE6FD"))
        }
        val toast = TextView(this).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#F8FAFC"))
            background = toastBg
            visibility = View.GONE
            setPadding(dpToPx(10f).toInt(), dpToPx(5f).toInt(), dpToPx(10f).toInt(), dpToPx(5f).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(4f).toInt()
            }
        }

        val dockWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
            setBackgroundColor(Color.TRANSPARENT)
            addView(robotView)
            addView(drawer)
            addView(toast)
        }

        val layer2Params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dpToPx(8f).toInt()
            y = dpToPx(112f).toInt()
        }

        var downRawX = 0f
        var downRawY = 0f
        var lastRawX = 0f
        var startParamX = 0
        var startParamY = 0
        var isDragging = false
        var lastTapAtMs = 0L

        robotView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    lastRawX = event.rawX
                    startParamX = layer2Params.x
                    startParamY = layer2Params.y
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val vdx = event.rawX - lastRawX
                    lastRawX = event.rawX
                    if (!isDragging && (abs(dx) > DRAG_SLOP_PX || abs(dy) > DRAG_SLOP_PX)) {
                        isDragging = true
                        setDrawerExpanded(false)
                    }
                    if (isDragging) {
                        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(this@OverlayService)
                        val maxX = maxOf(0, screenW - dockWrapper.width)
                        val maxY = maxOf(0, screenH - dockWrapper.height)
                        layer2Params.x = (startParamX - dx.toInt()).coerceIn(0, maxX)
                        layer2Params.y = (startParamY + dy.toInt()).coerceIn(0, maxY)
                        robotView.setDragLean((vdx / 20f).coerceIn(-1f, 1f))
                        runCatching { wm.updateViewLayout(dockWrapper, layer2Params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    robotView.setDragLean(0f)
                    if (!isDragging) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastTapAtMs in 1L..320L) {
                            lastTapAtMs = 0L
                            robotView.triggerSpinCelebrate()
                        } else {
                            lastTapAtMs = now
                            robotView.triggerTapBounce()
                            robotView.triggerGreetingWave(listOf("Hey!", "You rang?", "Ready!").random())
                            setDrawerExpanded(!drawerExpanded)
                        }
                    } else {
                        // Magnetic smooth snap to nearest edge (keeps drawer alignment clean)
                        val (screenW, _) = SkydiveAccessibilityService.screenSize(this@OverlayService)
                        val maxX = maxOf(0, screenW - dockWrapper.width)
                        val marginEnd = dpToPx(8f).toInt()
                        val targetX = if (layer2Params.x > maxX / 2) maxOf(0, maxX - marginEnd) else marginEnd
                        dockWrapper.gravity = if (targetX > maxX / 2) Gravity.START else Gravity.END
                        snapAnimator?.cancel()
                        snapAnimator = ValueAnimator.ofInt(layer2Params.x, targetX).apply {
                            duration = 260L
                            interpolator = android.view.animation.DecelerateInterpolator(2f)
                            addUpdateListener { anim ->
                                layer2Params.x = anim.animatedValue as Int
                                runCatching { wm.updateViewLayout(dockWrapper, layer2Params) }
                            }
                            start()
                        }
                    }
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    robotView.setDragLean(0f)
                    isDragging = false
                    true
                }
                else -> false
            }
        }

        val l2Added = runCatching {
            wm.addView(dockWrapper, layer2Params)
            true
        }.getOrDefault(false)

        if (!l2Added) {
            detachLayersSafely()
            stopSelf()
            return
        }

        rootDock = dockWrapper
        jarvisRobotView = robotView
        drawerRow = drawer
        toastLabel = toast
        drawerPauseChip = pauseChip
        drawerReelsChip = reelsChip
        drawerScrollChip = scrollChip
        drawerCharChip = charNameLabel
        pillParams = layer2Params
        layersAttached = true
        attachStatus(robotView, wm, overlayType)
        robotView.setCharacter(McpState.jarvisCharacter.value)
        robotView.updateState(
            McpState.mode.value,
            McpState.orbState.value,
            McpState.micRmsDb.value,
            McpState.speakAmplitude.value
        )
        updatePillAppearance(McpState.mode.value)
        updateOverlayVisibility(McpState.appInForeground.value)
        if (!McpState.appInForeground.value) {
            robotView.setAnimationActive(true)
            robotView.postDelayed({ robotView.triggerGreetingWave("You rang?") }, 260L)
        }
    }

    private fun onQuickAskClicked() {
        if (McpState.mode.value == AgentMode.PAUSE) {
            McpState.setMode(AgentMode.ACT)
            AgentPrefs.setMode(applicationContext, AgentMode.ACT)
        }
        val launch = Intent(applicationContext, MainActivity::class.java).apply {
            VoiceLaunch.authorize(this)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching { startActivity(launch) }
    }

    private fun onOpenAppClicked() {
        val launch = Intent(applicationContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching { startActivity(launch) }
    }

    private fun onQuickOcrClicked() {
        if (!AutomationSettings.isEnabled(applicationContext, AutomationFeature.SCREEN_CONTROL)) {
            showFloatingToast("Enable Screen Reading in Automation Studio")
            return
        }
        showFloatingToast("Scanning screen text…")
        scope.launch(Dispatchers.IO) {
            val res = runCatching {
                ImageToolsHub.extractScreenText(applicationContext, script = "auto")
            }.getOrNull()
            withContext(Dispatchers.Main) {
                if (res == null || !res.ok || res.text.isBlank()) {
                    showFloatingToast("No readable text found on screen")
                } else {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("JARVIS AI OCR", res.text))
                    McpState.appendLog("Floating OCR copied ${res.text.length} chars")
                    showFloatingToast("Copied ${res.text.length} chars to clipboard!")
                }
            }
        }
    }

    private fun onQuickSkipClicked() {
        if (!AutomationSettings.isEnabled(applicationContext, AutomationFeature.SCREEN_CONTROL)) {
            showFloatingToast("Enable Screen Reading in Automation Studio")
            return
        }
        scope.launch(Dispatchers.IO) {
            val outcome = SkydiveAccessibilityService.instance?.trySkipVisibleAd(forceManual = true)
            withContext(Dispatchers.Main) {
                showFloatingToast(outcome?.detail ?: "Turn on Screen Control to skip ads")
            }
        }
    }

    private fun onQuickReelsToggleClicked() {
        if (!AutomationSettings.isEnabled(applicationContext, AutomationFeature.REELS_AUTOMATION)) {
            showFloatingToast("Enable Reels Pilot in Automation Studio")
            return
        }
        val svc = SkydiveAccessibilityService.instance
        if (svc == null) {
            showFloatingToast("Turn on Screen Control to run Reels Pilot")
            return
        }
        val start = !McpState.reelsAutoScrollRunning.value
        val fg = SkydiveAccessibilityService.foregroundPackage().lowercase()
        val app = when {
            fg.contains("instagram.lite") -> "instagram lite"
            fg.contains("instagram") -> "instagram"
            fg.contains("tiktok") || fg.contains("musically") -> "tiktok"
            fg.contains("youtube") -> "youtube"
            fg.contains("facebook") -> "facebook"
            else -> "instagram"
        }
        val result = svc.toggleReelsAutoScroll(enable = start, appName = app, autoLoop=true)
        showFloatingToast(when {
            !start -> "Reels stopped"
            result["running"]?.toString() == "true" -> "Reels Pilot active in $app"
            else -> result["detail"]?.toString()?.trim('"') ?: "Open a reel and check Screen Control"
        })
    }

    private fun onQuickScrollToggleClicked() {
        if (!AutomationSettings.isEnabled(applicationContext, AutomationFeature.AUTO_SCROLL)) {
            showFloatingToast("Enable Auto-Scroll in Automation Studio")
            return
        }
        val svc = SkydiveAccessibilityService.instance
        if (svc == null) {
            showFloatingToast("Turn on Screen Control to auto-scroll")
            return
        }
        val start = !McpState.autoScrollRunning.value && !McpState.reelsAutoScrollRunning.value
        val result = svc.toggleAutoScroll(enable = start)
        showFloatingToast(when {
            !start -> "Scrolling stopped"
            result["running"]?.toString() == "true" -> "Watching for the next scroll"
            else -> "Couldn’t start scrolling on this screen"
        })
    }

    private fun onQuickTorchClicked() {
        val res = SystemSettingsHub.setFlashlight(applicationContext, null)
        showFloatingToast(res.detail)
    }

    private fun onPillClicked() {
        val current = McpState.mode.value
        if (current == AgentMode.PAUSE) {
            ai.skydive.agent.control.ExecutionControlGate.resumeAfterUserConfirmation(
                userConfirmed = true,
                acknowledgeUnresolved = true
            )
            McpState.setMode(AgentMode.ACT)
            AgentPrefs.setMode(applicationContext, AgentMode.ACT)
            jarvisRobotView?.triggerGreetingWave("Ready!")
            McpState.appendLog("Resumed via floating button")
            showFloatingToast("Resumed Act mode")
        } else {
            SkydiveAccessibilityService.bumpEpoch("floating_stop_pill", isUserTakeover = true)
            ai.skydive.agent.control.ExecutionControlGate.pauseByUserTakeover(reason = "floating_pill")
            McpState.setHighlight(null)
            McpState.setMode(AgentMode.PAUSE)
            AgentPrefs.setMode(applicationContext, AgentMode.PAUSE)
            jarvisRobotView?.triggerMood("sleep", 1200L)
            showFloatingToast("Paused — manual control")
        }
    }

    private fun updatePillAppearance(mode: AgentMode) {
        val paused = mode == AgentMode.PAUSE
        drawerPauseChip?.text = if (paused) "Resume" else "Pause"
        drawerPauseChip?.setTextColor(
            Color.parseColor(if (paused) "#34D399" else "#DFE6ED")
        )
    }

    private fun detachLayersSafely() {
        ScreenMarker.clear()
        observeJobs.forEach { it.cancel() }
        observeJobs.clear()
        toastJob?.cancel()
        snapAnimator?.cancel()
        snapAnimator = null
        jarvisRobotView?.setAnimationActive(false)
        highlightView?.stopAnimations()
        cursorView?.hideNow()
        floatingBrief?.close()
        floatingBrief = null
        holoView?.stopAll()
        val wm = windowManager
        if (wm != null) {
            highlightView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
            cursorView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
            holoView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
            statusJob?.cancel()
            statusLabel?.let { runCatching { wm.removeViewImmediate(it) } }
            statusLabel = null
            rootDock?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        }
        highlightView = null
        highlightParams = null
        cursorView = null
        holoView = null
        holoParams = null
        rootDock = null
        jarvisRobotView = null
        drawerRow = null
        toastLabel = null
        drawerPauseChip = null
        drawerReelsChip = null
        drawerScrollChip = null
        pillParams = null
        layersAttached = false
        drawerExpanded = false
    }

    private fun promoteToForeground(): Boolean {
        val notification = buildNotification()
        return runCatching {
            androidx.core.app.ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification,
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            )
            true
        }.onFailure { err ->
            McpState.appendLog("Overlay foreground deferred: ${err.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_notif)
            .setContentTitle("JARVIS AI Floating HUD")
            .setContentText("Quick OCR, Torch, Ad-Skip & 1-tap Stop button ready.")
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS AI Floating Helper",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun dpToPx(dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)

    /**
     * Layer 1 touch-passthrough canvas with smooth pulsing halo ring & tap ripple.
     * Auto-cancels animations immediately when target is null or view detaches (0 idle drain).
     */
    /**
     * Layer 1 touch-passthrough Visual Overlay ("SkyDrop" Companion + 3-Pass Contrast-Safe Ink):
     * - 3-Pass Stroke Rendering (Outer Glow -> Dark Contrast Halo #CC000000 -> Vivid Jade Core)
     *   so spotlights, circles, curved arrows, and numbered badges (`1..48`) stay 100% legible
     *   on both pure white apps and pitch-black dark-mode apps!
     * - Cubic Bezier Companion Flight (`P0 -> P1 -> P2 -> P3`) gliding smoothly between targets.
     * - Zero idle battery drain: animators stop immediately when cleared or detached.
     */
    private class HighlightCanvasView(context: Context) : View(context) {

        private var target: OverlayHighlight? = null
        private var pulsePhase = 0f
        private var flightProgress = 1f
        private var rippleProgress = 0f
        private var expireAlpha = 1f
        private var pulseAnimator: ValueAnimator? = null
        private var flightAnimator: ValueAnimator? = null
        private var rippleAnimator: ValueAnimator? = null
        private var expireRunnable: Runnable? = null

        private var startX = Float.NaN
        private var startY = Float.NaN
        private var endX = Float.NaN
        private var endY = Float.NaN

        private val rect = RectF()
        private val haloRect = RectF()
        private val chipRect = RectF()
        private val bezierPath = Path()
        private val bracketPath = Path()

        // Iron-Man Holographic Cyan 3-Pass Contrast-Safe Ink (matches HoloGlassOverlayView!)
        private val pass1GlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(8.0f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#5538BDF8")
        }

        private val pass2DarkHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(4.2f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#CC050B14")
        }

        private val pass3CoreStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2.2f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#9CCDEA")
        }

        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2.4f)
            strokeCap = Paint.Cap.SQUARE
            color = Color.parseColor("#DFE6ED")
        }

        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2.6f)
            color = Color.parseColor("#9CCDEA")
        }

        private val spotlightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#1A38BDF8")
        }

        private val dropBuddyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#DFE6ED")
        }

        private val dropHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2.2f)
            color = Color.parseColor("#CC38BDF8")
        }

        private val chipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#EB061324")
        }

        private val chipBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.1f)
            color = Color.parseColor("#A638BDF8")
        }

        private val chipTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
            color = Color.parseColor("#DFE6ED")
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) letterSpacing = 0.08f
        }

        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#04101E")
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        fun updateTarget(next: OverlayHighlight?) {
            val prevEndX = endX
            val prevEndY = endY
            expireRunnable?.let { removeCallbacks(it) }
            expireRunnable = null
            target = next
            expireAlpha = 1f
            if (next != null && (isValidTarget(next) || next.badges.isNotEmpty())) {
                val tx = next.pointerX
                val ty = next.pointerY
                if (tx.isFinite() && ty.isFinite()) {
                    if (prevEndX.isFinite() && prevEndY.isFinite() && (abs(tx - prevEndX) > 10f || abs(ty - prevEndY) > 10f)) {
                        startX = prevEndX
                        startY = prevEndY
                    } else {
                        startX = if (width > 0) width * 0.86f else tx
                        startY = if (height > 0) height * 0.72f else ty
                    }
                    endX = tx
                    endY = ty
                    startFlightAnimation()
                }
                if (next.kind == "ripple") {
                    startRippleBurst()
                } else {
                    startPulseIfNeeded()
                }
                if (next.autoExpireMs > 0L) {
                    val run = Runnable {
                        target = null
                        stopAnimations()
                        McpState.setHighlight(null)
                        postInvalidate()
                    }
                    expireRunnable = run
                    val maxExpire = if (next.kind == "teach") 30_000L else 12_000L
                    postDelayed(run, next.autoExpireMs.coerceIn(250L, maxExpire))
                }
            } else {
                stopAnimations()
            }
            postInvalidate()
        }

        fun stopAnimations() {
            expireRunnable?.let { removeCallbacks(it) }
            expireRunnable = null
            pulseAnimator?.cancel(); pulseAnimator = null
            flightAnimator?.cancel(); flightAnimator = null
            rippleAnimator?.cancel(); rippleAnimator = null
            pulsePhase = 0f
            flightProgress = 1f
            rippleProgress = 0f
            expireAlpha = 1f
        }

        override fun onDetachedFromWindow() {
            stopAnimations()
            super.onDetachedFromWindow()
        }

        private fun startFlightAnimation() {
            flightAnimator?.cancel()
            flightProgress = 0f
            flightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 200L
                interpolator = android.view.animation.DecelerateInterpolator(2.2f)
                addUpdateListener { anim ->
                    flightProgress = (anim.animatedValue as? Float) ?: 1f
                    invalidate()
                }
                start()
            }
        }

        private fun startRippleBurst() {
            rippleAnimator?.cancel()
            rippleProgress = 0f
            rippleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 560L
                interpolator = android.view.animation.DecelerateInterpolator(1.8f)
                addUpdateListener { anim ->
                    rippleProgress = (anim.animatedValue as? Float) ?: 1f
                    expireAlpha = (1f - rippleProgress * rippleProgress).coerceIn(0f, 1f)
                    invalidate()
                }
                start()
            }
        }

        private fun startPulseIfNeeded() {
            if (pulseAnimator?.isRunning == true) return
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1150L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { anim ->
                    pulsePhase = (anim.animatedValue as? Float) ?: 0f
                    invalidate()
                }
                start()
            }
        }

        private fun isValidTarget(h: OverlayHighlight): Boolean =
            h.leftPx.isFinite() &&
                h.topPx.isFinite() &&
                h.rightPx.isFinite() &&
                h.bottomPx.isFinite() &&
                h.rightPx > h.leftPx &&
                h.bottomPx > h.topPx

        private fun evalCubicBezier(t: Float, p0: Float, p1: Float, p2: Float, p3: Float): Float {
            val u = 1f - t
            return u * u * u * p0 + 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t * p3
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val h = target ?: return
            val a = expireAlpha.coerceIn(0f, 1f)
            if (a <= 0.02f) return

            pass1GlowPaint.alpha = (85 * a).toInt()
            pass2DarkHaloPaint.alpha = (204 * a).toInt()
            pass3CoreStrokePaint.alpha = (255 * a).toInt()
            bracketPaint.alpha = (240 * a).toInt()
            spotlightFillPaint.alpha = (28 * a).toInt()
            chipBgPaint.alpha = (232 * a).toInt()
            chipBorderPaint.alpha = (165 * a).toInt()
            chipTextPaint.alpha = (255 * a).toInt()

            // 1. Numbered HUD Badges (`1..48`)
            if (h.badges.isNotEmpty()) {
                val rBadge = dp(12f)
                for (b in h.badges) {
                    if (!b.centerX.isFinite() || !b.centerY.isFinite()) continue
                    canvas.drawCircle(b.centerX, b.centerY, rBadge + dp(1.8f), chipBgPaint)
                    dropHaloPaint.alpha = 255
                    canvas.drawCircle(b.centerX, b.centerY, rBadge, pass3CoreStrokePaint)
                    val ty = b.centerY - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
                    canvas.drawText(b.number.toString(), b.centerX, ty, badgeTextPaint)
                }
                if (!isValidTarget(h)) return
            }

            if (!isValidTarget(h)) return

            val radius = dp(12f)
            rect.set(h.leftPx, h.topPx, h.rightPx, h.bottomPx)

            // 2. Tap-confirmation shockwave ripple, passive TeachMode outline, OR sleek HUD corner-bracket reticle
            if (h.kind == "teach") {
                // SoloDive TeachMode.swift: calm passive static outline (never flashes, respects Reduce Motion)
                canvas.drawRoundRect(rect, dp(8f), dp(8f), pass2DarkHaloPaint)
                canvas.drawRoundRect(rect, dp(8f), dp(8f), pass3CoreStrokePaint)
                drawCornerBrackets(canvas, rect, dp(10f))
            } else if (h.kind == "ripple") {
                val cx = if (h.pointerX.isFinite()) h.pointerX else rect.centerX()
                val cy = if (h.pointerY.isFinite()) h.pointerY else rect.centerY()
                val baseR = maxOf(dp(18f), minOf(rect.width(), rect.height()) * 0.42f)
                val ringR = baseR * (0.55f + rippleProgress * 1.45f)
                ripplePaint.alpha = ((1f - rippleProgress) * 235).toInt().coerceIn(0, 255)
                ripplePaint.strokeWidth = dp(2.8f - rippleProgress * 1.4f)
                canvas.drawCircle(cx, cy, ringR, ripplePaint)
                canvas.drawCircle(cx, cy, baseR * 0.35f, dropBuddyPaint)
                drawCornerBrackets(canvas, rect, dp(10f))
            } else if (h.kind == "circle") {
                val cx = rect.centerX()
                val cy = rect.centerY()
                val rad = maxOf(rect.width(), rect.height()) * 0.54f + dp(pulsePhase * 4f)
                canvas.drawCircle(cx, cy, rad, pass1GlowPaint)
                canvas.drawCircle(cx, cy, rad, pass2DarkHaloPaint)
                canvas.drawCircle(cx, cy, rad, pass3CoreStrokePaint)
            } else {
                val haloExpand = dp(2f + pulsePhase * 6f)
                haloRect.set(
                    h.leftPx - haloExpand,
                    h.topPx - haloExpand,
                    h.rightPx + haloExpand,
                    h.bottomPx + haloExpand
                )
                canvas.drawRoundRect(rect, radius, radius, spotlightFillPaint)
                canvas.drawRoundRect(haloRect, radius + dp(3f), radius + dp(3f), pass1GlowPaint)
                canvas.drawRoundRect(rect, radius, radius, pass2DarkHaloPaint)
                canvas.drawRoundRect(rect, radius, radius, pass3CoreStrokePaint)
                drawCornerBrackets(canvas, rect, dp(12f))
            }

            // 3. Fast Bezier pointer flight comet (skip during ripple taps or when SkydiveCursorView owns the arrow)
            if (h.kind != "ripple" && !SkydiveAccessibilityService.isCursorOverlayAttached &&
                startX.isFinite() && startY.isFinite() && endX.isFinite() && endY.isFinite()) {
                val dx = endX - startX
                val dy = endY - startY
                val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
                val nx = -dy / dist
                val ny = dx / dist
                val lift = minOf(dist * 0.20f, dp(58f))
                val c1x = startX + 0.30f * dx + lift * nx
                val c1y = startY + 0.30f * dy + lift * ny
                val c2x = startX + 0.70f * dx + 0.65f * lift * nx
                val c2y = startY + 0.70f * dy + 0.65f * lift * ny

                if (flightProgress < 0.99f || h.kind == "arrow") {
                    val tStart = if (h.kind == "arrow") 0.15f else maxOf(0f, flightProgress - 0.35f)
                    val tEnd = if (h.kind == "arrow") 1f else flightProgress
                    bezierPath.reset()
                    val steps = 14
                    for (i in 0..steps) {
                        val t = tStart + (tEnd - tStart) * (i / steps.toFloat())
                        val px = evalCubicBezier(t, startX, c1x, c2x, endX)
                        val py = evalCubicBezier(t, startY, c1y, c2y, endY)
                        if (i == 0) bezierPath.moveTo(px, py) else bezierPath.lineTo(px, py)
                    }
                    canvas.drawPath(bezierPath, pass1GlowPaint)
                    canvas.drawPath(bezierPath, pass2DarkHaloPaint)
                    canvas.drawPath(bezierPath, pass3CoreStrokePaint)
                }

                val curX = evalCubicBezier(flightProgress, startX, c1x, c2x, endX)
                val curY = evalCubicBezier(flightProgress, startY, c1y, c2y, endY)
                dropHaloPaint.alpha = (220 * a).toInt()
                dropBuddyPaint.alpha = (255 * a).toInt()
                canvas.drawCircle(curX, curY, dp(6.5f), dropHaloPaint)
                canvas.drawCircle(curX, curY, dp(4.2f), dropBuddyPaint)
            }

            // 4. Compact Monospace HUD Callout Pill (skip during ripple taps — cursor renders its own pill)
            val label = if (h.kind == "ripple") "" else h.label.trim().uppercase(java.util.Locale.US).take(40)
            if (label.isNotEmpty() && width > 0 && height > 0) {
                val textW = chipTextPaint.measureText(label)
                val padH = dp(10f)
                val chipW = textW + padH * 2f
                val chipH = dp(26f)
                val chipLeft = h.leftPx.coerceIn(dp(10f), maxOf(dp(10f), width - chipW - dp(10f)))
                val aboveTop = h.topPx - chipH - dp(8f)
                val chipTop = if (aboveTop >= dp(36f)) {
                    aboveTop
                } else {
                    (h.bottomPx + dp(8f)).coerceAtMost(maxOf(dp(10f), height - chipH - dp(10f)))
                }
                if (chipLeft.isFinite() && chipTop.isFinite()) {
                    chipRect.set(chipLeft, chipTop, chipLeft + chipW, chipTop + chipH)
                    canvas.drawRoundRect(chipRect, dp(8f), dp(8f), chipBgPaint)
                    canvas.drawRoundRect(chipRect, dp(8f), dp(8f), chipBorderPaint)
                    val textY = chipRect.centerY() - (chipTextPaint.descent() + chipTextPaint.ascent()) / 2f
                    canvas.drawText(label, chipLeft + padH, textY, chipTextPaint)
                }
            }
        }

        private fun drawCornerBrackets(canvas: Canvas, r: RectF, lenRaw: Float) {
            val len = minOf(lenRaw, r.width() * 0.35f, r.height() * 0.35f)
            val pad = dp(3f)
            val l = r.left - pad
            val t = r.top - pad
            val rt = r.right + pad
            val b = r.bottom + pad
            bracketPath.reset()
            // Top-left, Top-right, Bottom-left, Bottom-right
            bracketPath.moveTo(l, t + len); bracketPath.lineTo(l, t); bracketPath.lineTo(l + len, t)
            bracketPath.moveTo(rt - len, t); bracketPath.lineTo(rt, t); bracketPath.lineTo(rt, t + len)
            bracketPath.moveTo(l, b - len); bracketPath.lineTo(l, b); bracketPath.lineTo(l + len, b)
            bracketPath.moveTo(rt - len, b); bracketPath.lineTo(rt, b); bracketPath.lineTo(rt, b - len)
            canvas.drawPath(bracketPath, bracketPaint)
        }

        private fun dp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    }
}
