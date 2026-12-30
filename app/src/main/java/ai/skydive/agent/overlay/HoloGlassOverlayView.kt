package ai.skydive.agent.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.content.res.ResourcesCompat
import ai.skydive.agent.R
import ai.skydive.agent.brain.RichExplanationHub
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.ui.theme.SkydivePaletteSpec
import ai.skydive.agent.ui.theme.resolveSkydivePalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Apple Liquid Glass Floating Spatial Overlay (visionOS / Fluid Interfaces inspired).
 *
 * Design & motion principles:
 * - **Liquid Glass Material:** Deep frosted translucency over the live display, specular top-edge
 *   catchlight, ultra-thin inner hairline rim, soft ambient depth shadow, zero hacker clutter.
 * - **Optical Typography:** Tight-tracked Display headline (`-0.025em`), calm uppercase eyebrow
 *   (`0.08em`), soft `1.42x` body leading, tabular counters (`1 / 4`), and smooth line-rise
 *   `cubic-bezier(0.16, 1, 0.3, 1)` text reveals (never mid-word truncation).
 * - **Fluid Direct Manipulation (1:1 & Interruptible):**
 *   - 1-finger drag anywhere on the glass card to reposition freely with velocity projection
 *     (`project(v, 0.992)`) and spring settle / rubber-band boundaries.
 *   - 2-finger pinch-to-zoom (`0.62x .. 1.85x`) scaling the entire floating glass window cleanly.
 *   - Double-tap on the photo toggles `1.0x ↔ 1.85x` portrait zoom (with pan while zoomed!).
 *   - Double-tap on the card header smoothly resets position & scale back to centered `1.0x`.
 *   - Horizontal swipe across the card body steps Previous / Next beat and speaks immediately.
 * - **Dual Mode:**
 *   - Briefing Mode (`!isScreenAnalysis`): Clean unobstructed portraits & formal glass cards.
 *   - Live Screen Scan (`isScreenAnalysis`): Full-screen 3-pass neon callouts + Bezier leader arrows
 *     over the real phone screen paired with a draggable/zoomable Liquid Glass bottom sheet.
 */
class HoloGlassOverlayView(context: Context) : View(context) {

    var onClose: (() -> Unit)? = null
    var onStopExplanation: (() -> Unit)? = null
    var onTogglePinClickThrough: ((Boolean) -> Unit)? = null
    var onBeatChanged: ((Int, HoloBeat) -> Unit)? = null
    var onSpeakBeat: ((String) -> Unit)? = null

    private var dossier: HoloDossier? = null
    private val briefingYear = Regex("""(?<![0-9])(?:1[5-9]|20)[0-9]{2}(?![0-9])""")
    private var activeBeatIndex = 0
    private var activePhotoIndex = 0
    private var loadedPhotos = ArrayList<Bitmap?>()
    private var isPinnedClickThrough = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var photoJob: Job? = null
    private var beatAdvanceJob: Job? = null

    // Spatial transform state (interruptible — gestures always read live current values!)
    private var cardOffsetX = 0f
    private var cardOffsetY = 0f
    private var cardScale = 1.0f
    private var photoZoom = 1.0f
    private var photoPanX = 0f
    private var photoPanY = 0f

    // Active drag tracking
    private var isDraggingCard = false
    private var isPanningPhoto = false
    private var isSwipingBeat = false
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragOriginOffsetX = 0f
    private var dragOriginOffsetY = 0f
    private var panOriginX = 0f
    private var panOriginY = 0f
    private var pressedControl: RectF? = null
    private var velocityTracker: VelocityTracker? = null
    private var showZoomBadgeUntilMs = 0L

    // Animation state (ALL stopped immediately on hide/detach -> zero idle battery drain)
    private var introProgress = 0f
    private var beatProgress = 0f
    private var spinDeg = 0f
    private var pulsePhase = 0f
    private var pointerX = Float.NaN
    private var pointerY = Float.NaN
    private var prevPointerX = Float.NaN
    private var prevPointerY = Float.NaN

    private var introAnim: ValueAnimator? = null
    private var beatAnim: ValueAnimator? = null
    private var springAnim: ValueAnimator? = null
    private var photoZoomAnim: ValueAnimator? = null
    private var scanLoopAnim: ValueAnimator? = null

    // Apple easeOutExpo curve from kinetic-typography skill: cubic-bezier(0.16, 1, 0.3, 1)
    private val easeOutExpo = PathInterpolator(0.16f, 1f, 0.3f, 1f)
    private val glideDecel = DecelerateInterpolator(2.2f)

    // Hit rects in LOCAL (transformed card) coordinates
    private val cardBaseRect = RectF()
    private val mediaLocalRect = RectF()
    private val headerLocalRect = RectF()
    private val bodyLocalRect = RectF()
    private val closeHit = RectF()
    private val pinHit = RectF()
    private val prevHit = RectF()
    private val stopHit = RectF()
    private val nextHit = RectF()
    private val zoomPillHit = RectF()
    private val zoomStepHits = ArrayList<Pair<Float, RectF>>()
    private val photoDotsHit = ArrayList<RectF>()
    private var blueprintHudEnabled = false

    // Reusable paths/rects
    private val tmpPath = Path()
    private val segPath = Path()
    private val pathMeasure = PathMeasure()
    private val tmpRect = RectF()
    private val fullScreenRect = RectF()

    // Curated Unicode-safe fonts (Manrope Clean default + Editorial / Studio / HUD + Devanagari)
    private val tfManropeBold: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.manrope_bold) }.getOrNull()
        ?: Typeface.create("sans-serif", Typeface.BOLD)
    private val tfManropeSemi: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.manrope_semibold) }.getOrNull()
        ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val tfMontserratBold: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.montserrat_bold) }.getOrNull()
        ?: tfManropeBold
    private val tfPlayfairBold: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.playfair_display_bold) }.getOrNull()
        ?: tfManropeBold
    private val tfNotoSerifReg: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.noto_serif_regular) }.getOrNull()
        ?: Typeface.SERIF
    private val tfSpaceMonoBold: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.space_mono_bold) }.getOrNull()
        ?: Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val tfCleanBody: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val tfDevaBold: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.noto_sans_devanagari_bold) }.getOrNull()
        ?: tfManropeBold
    private val tfDevaBody: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.noto_sans_devanagari_vf) }.getOrNull()
        ?: tfDevaBold

    private var activePalette: SkydivePaletteSpec = resolveSkydivePalette(AgentPrefs.getColorPalette(context))
    private var activeFontPreset: String = AgentPrefs.getFontPreset(context)
    private var eyebrowFont: Typeface = tfManropeSemi
    private var displayFont: Typeface = tfManropeBold
    private var mediumFont: Typeface = tfManropeSemi
    private var bodyFont: Typeface = tfCleanBody
    private var monoLabel: Typeface = tfSpaceMonoBold

    // Glass & Surface Paints
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glassHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glassRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
    }
    private val fillSoft = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = dp(0.8f) }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // Annotation Paints (strictly for Live Screen Analysis mode!)
    private val pass1Glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(8.5f)
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val pass2Halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(4.2f)
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#CC050810")
    }
    private val pass3Core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(2.2f)
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val arcTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1.4f)
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(5f)), 0f)
    }

    // Optical Text Paints
    private val eyebrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = eyebrowFont
        textSize = sp(10.5f)
        color = Color.argb(205, 226, 232, 240)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) letterSpacing = 0.08f
        setShadowLayer(dp(4f), 0f, dp(1f), Color.argb(140, 0, 0, 0))
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = displayFont
        textSize = sp(25f)
        color = Color.argb(252, 255, 255, 255)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) letterSpacing = -0.025f
        setShadowLayer(dp(6f), 0f, dp(1.5f), Color.argb(165, 0, 0, 0))
    }
    private val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = bodyFont
        textSize = sp(12.5f)
        color = Color.argb(225, 226, 232, 240)
        setShadowLayer(dp(4f), 0f, dp(1f), Color.argb(150, 0, 0, 0))
    }
    private val statKeyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = eyebrowFont
        textSize = sp(9f)
        color = Color.argb(165, 203, 213, 225)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) letterSpacing = 0.06f
    }
    private val statValPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mediumFont
        textSize = sp(12.5f)
        color = Color.argb(245, 248, 250, 252)
    }
    private val bodyTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = bodyFont
        textSize = sp(13.8f)
        color = Color.argb(246, 248, 250, 252)
        setShadowLayer(dp(5f), 0f, dp(1f), Color.argb(165, 0, 0, 0))
    }
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mediumFont
        textSize = sp(11.5f)
        textAlign = Paint.Align.CENTER
    }
    private val counterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mediumFont
        textSize = sp(11f)
        color = Color.argb(180, 226, 232, 240)
        textAlign = Paint.Align.CENTER
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) fontFeatureSettings = "tnum"
    }
    private val calloutTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = monoLabel
        textSize = sp(9.8f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) letterSpacing = 0.08f
    }
    private val calloutDetailPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = bodyFont
        textSize = sp(11.5f)
        color = Color.parseColor("#F8FAFC")
    }

    // Smooth pinch-to-zoom detector for the floating Liquid Glass window
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            springAnim?.cancel()
            val prevScale = cardScale
            val raw = (cardScale * detector.scaleFactor).coerceIn(MIN_CARD_SCALE, MAX_CARD_SCALE)
            cardScale = raw
            if (raw != prevScale) {
                showZoomBadgeUntilMs = System.currentTimeMillis() + 1200L
                clampCardOffsetsImmediate()
                invalidate()
            }
            return true
        }
    })

    // Double-tap zoom on photo & double-tap reset on header
    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val (lx, ly) = screenToLocal(e.x, e.y)
            if (mediaLocalRect.contains(lx, ly) && dossier?.photos?.isNotEmpty() == true) {
                val targetZoom = if (photoZoom > 1.25f) 1.0f else 1.85f
                animatePhotoZoom(targetZoom, 0f, 0f)
                return true
            }
            if (headerLocalRect.contains(lx, ly)) {
                animateCardTo(0f, 0f, 1.0f)
                return true
            }
            return false
        }
    })

    init {
        filterTouchesWhenObscured = true
        setLayerType(LAYER_TYPE_HARDWARE, null)
        applyVisualStyle(activePalette.id, activeFontPreset)
    }

    fun applyVisualStyle(paletteId: String, fontPresetId: String) {
        activePalette = resolveSkydivePalette(paletteId)
        activeFontPreset = fontPresetId.trim().lowercase()
        when (activeFontPreset) {
            "editorial" -> {
                displayFont = tfPlayfairBold
                eyebrowFont = tfManropeSemi
                mediumFont = tfManropeSemi
                bodyFont = tfNotoSerifReg
            }
            "studio" -> {
                displayFont = tfMontserratBold
                eyebrowFont = tfManropeSemi
                mediumFont = tfManropeSemi
                bodyFont = tfCleanBody
            }
            "hud" -> {
                displayFont = tfManropeBold
                eyebrowFont = tfSpaceMonoBold
                mediumFont = tfManropeSemi
                bodyFont = tfCleanBody
            }
            else -> {
                displayFont = tfManropeBold
                eyebrowFont = tfManropeSemi
                mediumFont = tfManropeSemi
                bodyFont = tfCleanBody
            }
        }
        eyebrowPaint.typeface = eyebrowFont
        titlePaint.typeface = displayFont
        subtitlePaint.typeface = bodyFont
        statKeyPaint.typeface = eyebrowFont
        statValPaint.typeface = mediumFont
        bodyTextPaint.typeface = bodyFont
        pillTextPaint.typeface = mediumFont
        counterPaint.typeface = if (activeFontPreset == "hud") tfSpaceMonoBold else mediumFont
        calloutTitlePaint.typeface = tfSpaceMonoBold
        calloutDetailPaint.typeface = bodyFont
        invalidate()
    }

    private fun applyScriptFonts(title: String, subtitle: String, body: String) {
        titlePaint.typeface = if (RichExplanationHub.containsDevanagari(title)) tfDevaBold else displayFont
        subtitlePaint.typeface = if (RichExplanationHub.containsDevanagari(subtitle)) tfDevaBody else bodyFont
        bodyTextPaint.typeface = if (RichExplanationHub.containsDevanagari(body)) tfDevaBody else bodyFont
    }

    fun setDossier(next: HoloDossier?) {
        val prev = dossier
        val sameId = prev?.id != null && prev.id == next?.id
        dossier = next
        if (next == null) {
            stopAll()
            photoJob?.cancel()
            beatAdvanceJob?.cancel()
            loadedPhotos.clear()
            visibility = GONE
            invalidate()
            return
        }
        if (sameId) {
            if (next.photos.size > loadedPhotos.size) {
                while (loadedPhotos.size < next.photos.size) loadedPhotos.add(null)
                loadPhotosAsync(next)
            }
            return
        }

        visibility = VISIBLE
        activeBeatIndex = 0
        activePhotoIndex = 0
        isPinnedClickThrough = false
        cardOffsetX = 0f
        cardOffsetY = 0f
        cardScale = 1.0f
        photoZoom = 1.0f
        photoPanX = 0f
        photoPanY = 0f
        prevPointerX = Float.NaN
        prevPointerY = Float.NaN
        pointerX = Float.NaN
        pointerY = Float.NaN

        loadedPhotos = ArrayList(List(next.photos.size) { null })
        loadPhotosAsync(next)

        startIntro(needsScanLoop = next.isScreenAnalysis)
        triggerBeat(0, autoAdvance = true)
        invalidate()
    }

    fun setPinnedClickThrough(pinned: Boolean) {
        isPinnedClickThrough = pinned
        invalidate()
    }

    fun stopAll() {
        introAnim?.cancel(); introAnim = null
        beatAnim?.cancel(); beatAnim = null
        springAnim?.cancel(); springAnim = null
        photoZoomAnim?.cancel(); photoZoomAnim = null
        scanLoopAnim?.cancel(); scanLoopAnim = null
        beatAdvanceJob?.cancel(); beatAdvanceJob = null
        velocityTracker?.recycle(); velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        stopAll()
        photoJob?.cancel()
        scope.cancel()
        super.onDetachedFromWindow()
    }

    private fun loadPhotosAsync(d: HoloDossier) {
        photoJob?.cancel()
        if (d.photos.isEmpty()) return
        photoJob = scope.launch {
            d.photos.forEachIndexed { idx, img ->
                val cached = RichExplanationHub.getCachedBitmap(img.url)
                if (cached != null) {
                    if (dossier?.id == d.id && idx < loadedPhotos.size) {
                        loadedPhotos[idx] = cached
                        invalidate()
                    }
                } else {
                    val bmp = withContext(Dispatchers.IO) { RichExplanationHub.loadBitmap(img.url, 960) }
                    if (bmp != null && dossier?.id == d.id && idx < loadedPhotos.size) {
                        loadedPhotos[idx] = bmp
                        invalidate()
                    }
                }
            }
        }
    }

    private fun startIntro(needsScanLoop: Boolean) {
        introAnim?.cancel()
        introProgress = 0f
        introAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = easeOutExpo
            addUpdateListener {
                introProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }

        scanLoopAnim?.cancel()
        if (needsScanLoop) {
            scanLoopAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 2800L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val v = it.animatedValue as Float
                    spinDeg = v * 360f
                    pulsePhase = (sin(v * Math.PI * 2.0).toFloat() + 1f) * 0.5f
                    invalidate()
                }
                start()
            }
        }
    }

    private fun triggerBeat(idx: Int, autoAdvance: Boolean) {
        val d = dossier ?: return
        if (d.beats.isEmpty()) return
        val clamped = idx.coerceIn(0, d.beats.lastIndex)
        activeBeatIndex = clamped
        val beat = d.beats[clamped]
        onBeatChanged?.invoke(clamped, beat)

        if (d.isScreenAnalysis) {
            prevPointerX = pointerX
            prevPointerY = pointerY
            val targetMark = beat.marks.firstOrNull { it.kind in setOf("ring", "arrow", "box", "badge", "spotlight") }
                ?: beat.marks.firstOrNull()
            if (targetMark != null) {
                pointerX = targetMark.x / 1000f
                pointerY = targetMark.y / 1000f
            }
        }

        if (d.photos.size > 1) {
            activePhotoIndex = clamped % d.photos.size
            if (photoZoom > 1.01f) animatePhotoZoom(1.0f, 0f, 0f)
        }

        beatAnim?.cancel()
        beatProgress = 0f
        beatAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L
            interpolator = easeOutExpo
            addUpdateListener {
                beatProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }

        beatAdvanceJob?.cancel()
        if (autoAdvance && d.beats.size > 1 && clamped < d.beats.lastIndex) {
            beatAdvanceJob = scope.launch {
                delay(beat.holdMs.coerceIn(2000L, 9_000L))
                if (dossier?.id == d.id && activeBeatIndex == clamped) {
                    triggerBeat(clamped + 1, autoAdvance = true)
                }
            }
        }
    }

    private fun animateCardTo(targetX: Float, targetY: Float, targetScale: Float) {
        springAnim?.cancel()
        val startX = cardOffsetX
        val startY = cardOffsetY
        val startS = cardScale
        springAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 340L
            interpolator = easeOutExpo
            addUpdateListener {
                val f = it.animatedValue as Float
                cardOffsetX = startX + (targetX - startX) * f
                cardOffsetY = startY + (targetY - startY) * f
                cardScale = startS + (targetScale - startS) * f
                invalidate()
            }
            start()
        }
    }

    private fun animatePhotoZoom(targetZoom: Float, targetPanX: Float, targetPanY: Float) {
        photoZoomAnim?.cancel()
        val sZ = photoZoom
        val sPX = photoPanX
        val sPY = photoPanY
        photoZoomAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = easeOutExpo
            addUpdateListener {
                val f = it.animatedValue as Float
                photoZoom = sZ + (targetZoom - sZ) * f
                photoPanX = sPX + (targetPanX - sPX) * f
                photoPanY = sPY + (targetPanY - sPY) * f
                invalidate()
            }
            start()
        }
    }

    private fun screenToLocal(sx: Float, sy: Float): Pair<Float, Float> {
        val cx = cardBaseRect.centerX() + cardOffsetX
        val cy = cardBaseRect.centerY() + cardOffsetY
        val sc = cardScale.coerceAtLeast(0.4f)
        val lx = (sx - cx) / sc + cardBaseRect.centerX()
        val ly = (sy - cy) / sc + cardBaseRect.centerY()
        return lx to ly
    }

    private fun transformedCardBounds(out: RectF) {
        val cx = cardBaseRect.centerX() + cardOffsetX
        val cy = cardBaseRect.centerY() + cardOffsetY
        val hw = cardBaseRect.width() * 0.5f * cardScale
        val hh = cardBaseRect.height() * 0.5f * cardScale
        out.set(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    // Apple WWDC 2018 exponential momentum projection formula: (v / 1000) * decel / (1 - decel)
    private fun projectVelocity(velocityPxPerSec: Float, decelRate: Float = 0.992f): Float =
        (velocityPxPerSec / 1000f) * decelRate / (1f - decelRate)

    private fun rubberband(overshoot: Float, dim: Float, c: Float = 0.55f): Float =
        (overshoot * dim * c) / (dim + c * abs(overshoot))

    private fun maxCardOffsets(): Pair<Float, Float> {
        val halfExtraW = maxOf(0f, (cardBaseRect.width() * cardScale - width) * 0.5f)
        val halfExtraH = maxOf(0f, (cardBaseRect.height() * cardScale - height) * 0.5f)
        val maxX = ((width - cardBaseRect.width() * cardScale) * 0.5f).coerceAtLeast(0f) + halfExtraW + dp(28f)
        val maxY = ((height - cardBaseRect.height() * cardScale) * 0.5f).coerceAtLeast(0f) + halfExtraH + dp(40f)
        return maxX to maxY
    }

    private fun clampCardOffsetsImmediate() {
        val (maxX, maxY) = maxCardOffsets()
        cardOffsetX = cardOffsetX.coerceIn(-maxX, maxX)
        cardOffsetY = cardOffsetY.coerceIn(-maxY, maxY)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val d = dossier ?: return false
        if (isPinnedClickThrough) return false

        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(event)

        val (lx, ly) = screenToLocal(event.x, event.y)
        transformedCardBounds(tmpRect)
        val insideCard = tmpRect.contains(event.x, event.y)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!insideCard) return false
                springAnim?.cancel()
                pressedControl = hitControlAt(lx, ly)
                dragStartRawX = event.x
                dragStartRawY = event.y
                dragOriginOffsetX = cardOffsetX
                dragOriginOffsetY = cardOffsetY
                panOriginX = photoPanX
                panOriginY = photoPanY
                isDraggingCard = false
                isPanningPhoto = false
                isSwipingBeat = false
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (scaleDetector.isInProgress || event.pointerCount > 1) {
                    pressedControl = null
                    isDraggingCard = false
                    isPanningPhoto = false
                    return true
                }
                val dx = event.x - dragStartRawX
                val dy = event.y - dragStartRawY
                val slop = dp(10f)
                if (!isDraggingCard && !isPanningPhoto && !isSwipingBeat && (abs(dx) > slop || abs(dy) > slop)) {
                    pressedControl = null
                    val startLocal = screenToLocal(dragStartRawX, dragStartRawY)
                    when {
                        photoZoom > 1.05f && mediaLocalRect.contains(startLocal.first, startLocal.second) -> {
                            isPanningPhoto = true
                        }
                        d.beats.size > 1 && bodyLocalRect.contains(startLocal.first, startLocal.second) && abs(dx) > abs(dy) * 1.4f -> {
                            isSwipingBeat = true
                        }
                        else -> {
                            isDraggingCard = true
                        }
                    }
                }

                if (isPanningPhoto) {
                    val maxPanX = (mediaLocalRect.width() * (photoZoom - 1f) * 0.5f).coerceAtLeast(0f)
                    val maxPanY = (mediaLocalRect.height() * (photoZoom - 1f) * 0.5f).coerceAtLeast(0f)
                    photoPanX = (panOriginX + dx / cardScale).coerceIn(-maxPanX, maxPanX)
                    photoPanY = (panOriginY + dy / cardScale).coerceIn(-maxPanY, maxPanY)
                    invalidate()
                } else if (isDraggingCard) {
                    val (maxX, maxY) = maxCardOffsets()
                    val rawX = dragOriginOffsetX + dx
                    val rawY = dragOriginOffsetY + dy
                    // Smooth Apple rubber-band resistance at screen edges
                    cardOffsetX = when {
                        rawX > maxX -> maxX + rubberband(rawX - maxX, width.toFloat())
                        rawX < -maxX -> -maxX - rubberband(-maxX - rawX, width.toFloat())
                        else -> rawX
                    }
                    cardOffsetY = when {
                        rawY > maxY -> maxY + rubberband(rawY - maxY, height.toFloat())
                        rawY < -maxY -> -maxY - rubberband(-maxY - rawY, height.toFloat())
                        else -> rawY
                    }
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val dx = event.x - dragStartRawX
                val tapped = pressedControl
                pressedControl = null

                if (isSwipingBeat) {
                    isSwipingBeat = false
                    if (abs(dx) > dp(42f)) {
                        val nextIdx = if (dx < 0) (activeBeatIndex + 1).coerceAtMost(d.beats.lastIndex)
                        else (activeBeatIndex - 1).coerceAtLeast(0)
                        if (nextIdx != activeBeatIndex) {
                            triggerBeat(nextIdx, autoAdvance = false)
                            d.beats.getOrNull(nextIdx)?.say?.takeIf { it.isNotBlank() }?.let { onSpeakBeat?.invoke(it) }
                        }
                    }
                } else if (isDraggingCard) {
                    isDraggingCard = false
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.xVelocity ?: 0f
                    val vy = velocityTracker?.yVelocity ?: 0f
                    val (maxX, maxY) = maxCardOffsets()
                    val projectedX = (cardOffsetX + projectVelocity(vx)).coerceIn(-maxX, maxX)
                    val projectedY = (cardOffsetY + projectVelocity(vy)).coerceIn(-maxY, maxY)
                    animateCardTo(projectedX, projectedY, cardScale)
                } else if (isPanningPhoto) {
                    isPanningPhoto = false
                } else if (tapped != null && tapped.contains(lx, ly)) {
                    handleControlTap(tapped, d)
                }

                velocityTracker?.recycle()
                velocityTracker = null
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                pressedControl = null
                isDraggingCard = false
                isPanningPhoto = false
                isSwipingBeat = false
                velocityTracker?.recycle()
                velocityTracker = null
                invalidate()
                return true
            }
        }
        return insideCard
    }

    private fun hitControlAt(lx: Float, ly: Float): RectF? = when {
        closeHit.contains(lx, ly) -> closeHit
        pinHit.contains(lx, ly) -> pinHit
        prevHit.contains(lx, ly) -> prevHit
        stopHit.contains(lx, ly) -> stopHit
        nextHit.contains(lx, ly) -> nextHit
        zoomPillHit.contains(lx, ly) -> zoomPillHit
        zoomStepHits.any { it.second.contains(lx, ly) } -> zoomStepHits.first { it.second.contains(lx, ly) }.second
        else -> photoDotsHit.firstOrNull { it.contains(lx, ly) }
    }

    private fun handleControlTap(hit: RectF, d: HoloDossier) {
        when {
            hit === closeHit || hit === stopHit -> {
                onStopExplanation?.invoke()
                onClose?.invoke()
                setDossier(null)
            }
            hit === pinHit -> {
                val nextPin = !isPinnedClickThrough
                isPinnedClickThrough = nextPin
                onTogglePinClickThrough?.invoke(nextPin)
                invalidate()
            }
            hit === zoomPillHit -> {
                blueprintHudEnabled = !blueprintHudEnabled
                if (blueprintHudEnabled && photoZoom < 1.2f) {
                    animatePhotoZoom(1.5f, 0f, 0f)
                } else if (!blueprintHudEnabled && photoZoom > 1.05f) {
                    animatePhotoZoom(1.0f, 0f, 0f)
                }
                startIntro(needsScanLoop = blueprintHudEnabled || d.isScreenAnalysis)
                invalidate()
            }
            hit === prevHit -> {
                if (activeBeatIndex > 0) {
                    triggerBeat(activeBeatIndex - 1, autoAdvance = false)
                    d.beats.getOrNull(activeBeatIndex)?.say?.takeIf { it.isNotBlank() }?.let { onSpeakBeat?.invoke(it) }
                }
            }
            hit === nextHit -> {
                val target = if (activeBeatIndex < d.beats.lastIndex) activeBeatIndex + 1 else 0
                triggerBeat(target, autoAdvance = target == 0)
                d.beats.getOrNull(activeBeatIndex)?.say?.takeIf { it.isNotBlank() }?.let { onSpeakBeat?.invoke(it) }
            }
            else -> {
                val zoomTap = zoomStepHits.firstOrNull { it.second === hit }
                if (zoomTap != null) {
                    blueprintHudEnabled = true
                    animatePhotoZoom(zoomTap.first, 0f, 0f)
                    startIntro(needsScanLoop = true)
                    return
                }
                val dotIdx = photoDotsHit.indexOfFirst { it === hit }
                if (dotIdx in d.photos.indices) {
                    activePhotoIndex = dotIdx
                    animatePhotoZoom(1.0f, 0f, 0f)
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = dossier ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val q = introProgress.coerceIn(0f, 1f)
        val activeBeat = d.beats.getOrNull(activeBeatIndex)
        val activeBodyText = activeBeat?.say?.ifBlank { d.summary } ?: d.summary
        applyScriptFonts(d.title, d.subtitle, activeBodyText)

        // Pure zero-background transparency: no dark veil dimming your real phone screen!
        // Only the floating glass briefing, callout rings, and text sit over your live display.

        // Only draw 3-pass neon callouts on Live Screen Analysis mode (e.g. tiger teeth / UI parts)!
        if (d.isScreenAnalysis && activeBeat != null) {
            fullScreenRect.set(0f, 0f, w, h)
            drawAnnotationLayer(canvas, fullScreenRect, activeBeat.marks, beatProgress, isFullScreen = true)
        }

        // Compute base card rect tightly wrapped around ONLY necessary content (zero giant empty box!)
        val marginH = dp(18f)
        val panelW = (w - marginH * 2f).coerceAtMost(dp(420f))
        val panelLeft = (w - panelW) * 0.5f
        val panelH = if (d.isScreenAnalysis) {
            dp(168f)
        } else {
            val innerMeasureW = (panelW - dp(40f)).toInt().coerceAtLeast(160)
            val titleH = StaticLayout.Builder.obtain(d.title, 0, d.title.length, titlePaint, innerMeasureW)
                .setMaxLines(2).setLineSpacing(0f, 1.04f).build().height
            val subH = if (d.subtitle.isNotBlank()) dp(20f) else 0f
            val pillsH = if (d.stats.isNotEmpty()) dp(37f) else 0f
            val photoH = if (d.photos.isNotEmpty()) dp(216f) else 0f
            val bodyStr = activeBeat?.say?.ifBlank { d.summary } ?: d.summary
            val bodyH = StaticLayout.Builder.obtain(bodyStr, 0, bodyStr.length, bodyTextPaint, innerMeasureW)
                .setMaxLines(6).setLineSpacing(dp(2.5f), 1.15f).build().height
            val needed = dp(10f + 14f + 26f) + titleH + subH + pillsH + photoH + dp(18f) + bodyH + dp(62f)
            val maxAvail = (h - dp(110f)).coerceAtLeast(dp(220f))
            needed.coerceIn(dp(196f), maxAvail)
        }
        val panelTop = if (d.isScreenAnalysis) {
            h - panelH - dp(40f)
        } else {
            (h - panelH) * 0.48f
        }
        cardBaseRect.set(panelLeft, panelTop, panelLeft + panelW, panelTop + panelH)

        // Apply Apple optical entrance scale (0.94 -> 1.0) + user drag/pinch spatial transform!
        val introScale = 0.94f + 0.06f * q
        val introSlide = (1f - q) * dp(20f)
        val pivotX = cardBaseRect.centerX() + cardOffsetX
        val pivotY = cardBaseRect.centerY() + cardOffsetY
        val totalScale = cardScale * introScale
        val glassAlpha = if (isPinnedClickThrough) q * 0.78f else q

        canvas.save()
        canvas.translate(cardOffsetX, cardOffsetY + introSlide)
        canvas.scale(totalScale, totalScale, cardBaseRect.centerX(), cardBaseRect.centerY())

        if (d.isScreenAnalysis) {
            drawLiquidGlassCompactCard(canvas, cardBaseRect, d, activeBeat, glassAlpha)
        } else {
            drawLiquidGlassBriefingCard(canvas, cardBaseRect, d, activeBeat, glassAlpha)
        }

        // Transient floating zoom % indicator pill during pinch-to-zoom
        if (System.currentTimeMillis() < showZoomBadgeUntilMs) {
            val zLabel = "${(cardScale * 100f).toInt()}%"
            val zw = dp(52f)
            val zh = dp(22f)
            val zx = cardBaseRect.centerX() - zw * 0.5f
            val zy = cardBaseRect.top - zh - dp(8f)
            tmpRect.set(zx, zy, zx + zw, zy + zh)
            fillSoft.color = Color.argb(210, 14, 18, 28)
            canvas.drawRoundRect(tmpRect, zh * 0.5f, zh * 0.5f, fillSoft)
            glassRimPaint.color = Color.argb(95, 255, 255, 255)
            glassRimPaint.strokeWidth = dp(0.9f)
            canvas.drawRoundRect(tmpRect, zh * 0.5f, zh * 0.5f, glassRimPaint)
            pillTextPaint.color = Color.WHITE
            pillTextPaint.textSize = sp(10.5f)
            canvas.drawText(zLabel, tmpRect.centerX(), tmpRect.centerY() + dp(3.8f), pillTextPaint)
        }

        canvas.restore()
    }

    private fun drawLiquidGlassBriefingCard(
        canvas: Canvas,
        r: RectF,
        d: HoloDossier,
        activeBeat: HoloBeat?,
        q: Float
    ) {
        val corner = dp(28f)
        drawAppleLiquidGlassSurface(canvas, r, corner, q)

        val padH = dp(20f)
        val innerL = r.left + padH
        val innerR = r.right - padH
        val innerW = innerR - innerL
        var y = r.top + dp(10f)

        // iOS Grabber Pill (subtle affordance: drag to move, double-tap to reset!)
        val grabW = dp(38f)
        val grabH = dp(4.2f)
        fillSoft.color = Color.argb((115 * q).toInt(), 255, 255, 255)
        canvas.drawRoundRect(RectF(r.centerX() - grabW * 0.5f, y, r.centerX() + grabW * 0.5f, y + grabH), grabH * 0.5f, grabH * 0.5f, fillSoft)
        y += dp(14f)

        // Header row (double-tap resets position & scale!)
        headerLocalRect.set(r.left, r.top, r.right, y + dp(68f))
        eyebrowPaint.alpha = (180 * q).toInt()
        val year = activeBeat?.say?.let { briefingYear.find(it)?.value }
        val heading = if (d.beats.size > 1) {
            "Part ${activeBeatIndex + 1} of ${d.beats.size}" + (year?.let { "  ·  $it" } ?: "")
        } else d.code.lowercase(Locale.US).replaceFirstChar { it.uppercase() }
        val eyebrow = android.text.TextUtils.ellipsize(heading, android.text.TextPaint(eyebrowPaint), (innerW - dp(148f)).coerceAtLeast(1f), android.text.TextUtils.TruncateAt.END).toString()
        canvas.drawText(eyebrow, innerL, y + dp(12f), eyebrowPaint)

        // Top-right subtle Apple capsule controls (`Scan` / `Pass` / `✕`)
        val capH = dp(26f)
        closeHit.set(innerR - capH, y - dp(4f), innerR, y + capH - dp(4f))
        pinHit.set(closeHit.left - dp(54f), y - dp(4f), closeHit.left - dp(7f), y + capH - dp(4f))
        zoomPillHit.set(pinHit.left - dp(58f), y - dp(4f), pinHit.left - dp(7f), y + capH - dp(4f))
        drawAppleCapsuleButton(canvas, closeHit, "✕", false, pressedControl === closeHit, q)
        drawAppleCapsuleButton(canvas, pinHit, if (isPinnedClickThrough) "Pin" else "Pass", isPinnedClickThrough, pressedControl === pinHit, q)
        if (d.photos.isNotEmpty()) {
            drawAppleCapsuleButton(canvas, zoomPillHit, if (blueprintHudEnabled) "Optic" else "Zoom", blueprintHudEnabled, pressedControl === zoomPillHit, q)
        } else {
            zoomPillHit.setEmpty()
        }

        y += dp(26f)

        // Optical Display Headline (tight `-0.025em` tracking)
        titlePaint.alpha = (250 * q).toInt()
        val titleLayout = StaticLayout.Builder.obtain(d.title, 0, d.title.length, titlePaint, innerW.toInt())
            .setMaxLines(2)
            .setLineSpacing(0f, 1.04f)
            .build()
        canvas.save()
        canvas.translate(innerL, y)
        titleLayout.draw(canvas)
        canvas.restore()
        y += titleLayout.height + dp(2f)

        if (d.subtitle.isNotBlank()) {
            subtitlePaint.alpha = (195 * q).toInt()
            canvas.drawText(d.subtitle.take(48), innerL, y + dp(13f), subtitlePaint)
            y += dp(20f)
        }

        // Metadata pills row (`Born · June 28, 1971` | `Founded · 2002`)
        if (d.stats.isNotEmpty()) {
            var px = innerL
            val pillH = dp(25f)
            val gap = dp(7f)
            for (stat in d.stats.take(3)) {
                val txt = "${stat.label.lowercase(Locale.US).replaceFirstChar { it.uppercase() }} · ${stat.value}"
                statValPaint.typeface = if (RichExplanationHub.containsDevanagari(txt)) tfDevaBold else mediumFont
                statValPaint.textSize = sp(11f)
                val tw = statValPaint.measureText(txt) + dp(18f)
                if (px + tw > innerR && px > innerL) break
                tmpRect.set(px, y, min(px + tw, innerR), y + pillH)
                fillSoft.color = Color.argb((42 * q).toInt(), 255, 255, 255)
                canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, fillSoft)
                glassRimPaint.color = Color.argb((58 * q).toInt(), 255, 255, 255)
                glassRimPaint.strokeWidth = dp(0.75f)
                canvas.drawRoundRect(tmpRect, pillH * 0.5f, pillH * 0.5f, glassRimPaint)
                statValPaint.alpha = (232 * q).toInt()
                val ty = tmpRect.centerY() - (statValPaint.descent() + statValPaint.ascent()) * 0.5f
                canvas.drawText(txt.take(28), px + dp(9f), ty, statValPaint)
                px += tw + gap
            }
            y += pillH + dp(12f)
        }

        // Unobstructed crystal-clear portrait viewport (tap `Zoom` for Image-1 holographic blueprint optics + 1x..3.2x zoom!)
        photoDotsHit.clear()
        zoomStepHits.clear()
        val footerReserve = dp(134f)
        if (d.photos.isNotEmpty() && r.bottom - footerReserve - y > dp(110f)) {
            val photoH = (r.bottom - footerReserve - y).coerceIn(dp(150f), dp(264f))
            mediaLocalRect.set(innerL, y, innerR, y + photoH)
            drawApplePhotoFrame(canvas, mediaLocalRect, d, q)
            if (blueprintHudEnabled || photoZoom > 1.15f) {
                drawHolographicBlueprintLens(canvas, mediaLocalRect, q)
            }
            y = mediaLocalRect.bottom + dp(8f)

            // Interactive Webcam-Style Optical Zoom Strip (`1x · 1.5x · 2.2x · 3.2x`) when Zoom/Optic is active
            if (blueprintHudEnabled || photoZoom > 1.15f) {
                val levels = listOf(1.0f to "1×", 1.5f to "1.5×", 2.2f to "2.2×", 3.2f to "3.2×")
                val zH = dp(23f)
                val zW = dp(44f)
                val zGap = dp(6f)
                val totalZW = levels.size * zW + (levels.size - 1) * zGap
                var zx = r.centerX() - totalZW * 0.5f
                for ((lvl, label) in levels) {
                    val zr = RectF(zx, y, zx + zW, y + zH)
                    val activeLvl = abs(photoZoom - lvl) < 0.25f
                    drawAppleCapsuleButton(canvas, zr, label, activeLvl, pressedControl === zr, q)
                    zoomStepHits.add(lvl to zr)
                    zx += zW + zGap
                }
                y += zH + dp(6f)
            } else if (d.photos.size > 1) {
                val dotR = dp(3.1f)
                val gap = dp(10f)
                val totalW = d.photos.size * (dotR * 2f) + (d.photos.size - 1) * gap
                var dx = r.centerX() - totalW * 0.5f + dotR
                for (i in d.photos.indices) {
                    val active = i == activePhotoIndex
                    fillSoft.color = if (active) Color.argb((240 * q).toInt(), 255, 255, 255)
                    else Color.argb((85 * q).toInt(), 255, 255, 255)
                    canvas.drawCircle(dx, y + dp(3f), if (active) dotR * 1.25f else dotR, fillSoft)
                    photoDotsHit.add(RectF(dx - dp(10f), y - dp(9f), dx + dp(10f), y + dp(13f)))
                    dx += dotR * 2f + gap
                }
                y += dp(14f)
            } else {
                y += dp(4f)
            }
        } else {
            mediaLocalRect.setEmpty()
        }

        // Subtle translucent divider hairline
        // A segmented reading guide follows the current chapter without changing card bounds.
        if (d.beats.size > 1) {
            val accent = activePalette.glassRimAccentRgb
            val gap = dp(4f)
            val span = (innerW - gap * (d.beats.size - 1)) / d.beats.size
            d.beats.indices.forEach { index ->
                val x = innerL + index * (span + gap)
                fillSoft.color = Color.argb((q * if (index < activeBeatIndex) 148 else 52).toInt(), 220, 235, 245)
                canvas.drawRoundRect(x, y - dp(1f), x + span, y + dp(1f), dp(1f), dp(1f), fillSoft)
                if (index == activeBeatIndex) {
                    fillSoft.color = Color.argb((q * 255).toInt(), accent.first, accent.second, accent.third)
                    canvas.drawRoundRect(x, y - dp(1.5f), x + span * beatProgress.coerceIn(0f, 1f), y + dp(1.5f), dp(1.5f), dp(1.5f), fillSoft)
                }
            }
        }
        dividerPaint.color = Color.argb((42 * q).toInt(), 255, 255, 255)
        canvas.drawLine(innerL, y, innerR, y, dividerPaint)
        y += dp(10f)

        // Optical kinetic-typography body reveal (line rise + opacity fade — NO mid-word cutting!)
        val controlsTop = r.bottom - dp(54f)
        bodyLocalRect.set(innerL, y, innerR, controlsTop)
        val capText = activeBeat?.say?.ifBlank { d.summary } ?: d.summary
        val riseY = (1f - beatProgress.coerceIn(0f, 1f)) * dp(12f)
        val textAlpha = ((0.35f + 0.65f * beatProgress.coerceIn(0f, 1f)) * 242f * q).toInt().coerceIn(0, 255)
        val maxLines = ((controlsTop - y - dp(6f)) / dp(19f)).toInt().coerceIn(2, 6)

        bodyTextPaint.alpha = textAlpha
        val bodyLayout = StaticLayout.Builder.obtain(capText, 0, capText.length, bodyTextPaint, innerW.toInt())
            .setMaxLines(maxLines)
            .setLineSpacing(dp(2.5f), 1.15f)
            .build()
        canvas.save()
        canvas.clipRect(innerL, y - dp(2f), innerR, controlsTop - dp(4f))
        canvas.translate(innerL, y + riseY)
        bodyLayout.draw(canvas)
        canvas.restore()

        // Bottom Apple Liquid Glass control dock: show arrows/counter ONLY when multiple beats exist!
        val btnH = dp(34f)
        val btnY = r.bottom - btnH - dp(14f)
        if (d.beats.size > 1) {
            prevHit.set(innerL, btnY, innerL + dp(44f), btnY + btnH)
            stopHit.set(prevHit.right + dp(8f), btnY, prevHit.right + dp(80f), btnY + btnH)
            nextHit.set(innerR - dp(44f), btnY, innerR, btnY + btnH)
            drawAppleCapsuleButton(canvas, prevHit, "‹", false, pressedControl === prevHit, q)
            drawAppleStopPill(canvas, stopHit, pressedControl === stopHit, q)
            drawAppleCapsuleButton(canvas, nextHit, if (activeBeatIndex < d.beats.lastIndex) "›" else "↺", false, pressedControl === nextHit, q)
            counterPaint.alpha = (205 * q).toInt()
            val counterX = (stopHit.right + nextHit.left) * 0.5f
            val counterY = btnY + btnH * 0.5f - (counterPaint.descent() + counterPaint.ascent()) * 0.5f
            if (nextHit.left - stopHit.right > dp(38f)) {
                canvas.drawText("${activeBeatIndex + 1} / ${d.beats.size}", counterX, counterY, counterPaint)
            }
        } else {
            prevHit.setEmpty()
            nextHit.setEmpty()
            stopHit.set(innerL, btnY, innerL + dp(82f), btnY + btnH)
            drawAppleStopPill(canvas, stopHit, pressedControl === stopHit, q)
        }
    }

    private fun drawLiquidGlassCompactCard(
        canvas: Canvas,
        r: RectF,
        d: HoloDossier,
        activeBeat: HoloBeat?,
        q: Float
    ) {
        drawAppleLiquidGlassSurface(canvas, r, dp(24f), q)
        val padH = dp(16f)
        val innerL = r.left + padH
        val innerR = r.right - padH
        val innerW = innerR - innerL
        var y = r.top + dp(9f)

        val grabW = dp(34f)
        fillSoft.color = Color.argb((110 * q).toInt(), 255, 255, 255)
        canvas.drawRoundRect(RectF(r.centerX() - grabW * 0.5f, y, r.centerX() + grabW * 0.5f, y + dp(3.8f)), dp(2f), dp(2f), fillSoft)
        y += dp(13f)

        headerLocalRect.set(r.left, r.top, r.right, y + dp(24f))
        eyebrowPaint.alpha = (200 * q).toInt()
        canvas.drawText(d.title.take(28), innerL, y + dp(12f), eyebrowPaint)

        val capH = dp(24f)
        closeHit.set(innerR - capH, y - dp(4f), innerR, y + capH - dp(4f))
        pinHit.set(closeHit.left - dp(50f), y - dp(4f), closeHit.left - dp(6f), y + capH - dp(4f))
        drawAppleCapsuleButton(canvas, closeHit, "✕", false, pressedControl === closeHit, q)
        drawAppleCapsuleButton(canvas, pinHit, if (isPinnedClickThrough) "Pin" else "Pass", isPinnedClickThrough, pressedControl === pinHit, q)
        y += dp(26f)

        val cap = activeBeat?.say?.ifBlank { d.summary } ?: d.summary
        val controlsTop = r.bottom - dp(46f)
        bodyLocalRect.set(innerL, y, innerR, controlsTop)
        mediaLocalRect.setEmpty()
        photoDotsHit.clear()

        bodyTextPaint.alpha = ((0.4f + 0.6f * beatProgress.coerceIn(0f, 1f)) * 245f * q).toInt().coerceIn(0, 255)
        val layout = StaticLayout.Builder.obtain(cap, 0, cap.length, bodyTextPaint, innerW.toInt())
            .setMaxLines(3)
            .setLineSpacing(dp(2f), 1.12f)
            .build()
        canvas.save()
        canvas.translate(innerL, y + (1f - beatProgress.coerceIn(0f, 1f)) * dp(8f))
        layout.draw(canvas)
        canvas.restore()

        val btnH = dp(30f)
        val btnY = r.bottom - btnH - dp(12f)
        if (d.beats.size > 1) {
            prevHit.set(innerL, btnY, innerL + dp(40f), btnY + btnH)
            stopHit.set(prevHit.right + dp(8f), btnY, prevHit.right + dp(76f), btnY + btnH)
            nextHit.set(innerR - dp(40f), btnY, innerR, btnY + btnH)
            drawAppleCapsuleButton(canvas, prevHit, "‹", false, pressedControl === prevHit, q)
            drawAppleStopPill(canvas, stopHit, pressedControl === stopHit, q)
            drawAppleCapsuleButton(canvas, nextHit, if (activeBeatIndex < d.beats.lastIndex) "›" else "↺", false, pressedControl === nextHit, q)

            counterPaint.alpha = (185 * q).toInt()
            val midX = (stopHit.right + nextHit.left) * 0.5f
            if (nextHit.left - stopHit.right > dp(34f)) {
                canvas.drawText("${activeBeatIndex + 1} / ${d.beats.size}", midX, btnY + dp(19f), counterPaint)
            }
        } else {
            prevHit.setEmpty()
            nextHit.setEmpty()
            stopHit.set(innerL, btnY, innerL + dp(78f), btnY + btnH)
            drawAppleStopPill(canvas, stopHit, pressedControl === stopHit, q)
        }
    }

    /**
     * Multi-layered Apple Liquid Glass surface: soft depth shadow + frosted translucent body +
     * specular top catchlight + delicate white inner hairline rim.
     */
    // Cached Liquid Glass shaders — zero shader allocations during drag/pinch/reveal animations!
    private var glassShaderKey = ""
    private var cachedGlassFillShader: Shader? = null
    private var cachedGlassSheenShader: Shader? = null
    private var cachedGlassRimShader: Shader? = null

    private fun drawAppleLiquidGlassSurface(canvas: Canvas, r: RectF, radius: Float, q: Float) {
        val topRgb = activePalette.glassTopRgb
        val midRgb = activePalette.glassMidRgb
        val botRgb = activePalette.glassBotRgb
        val rimRgb = activePalette.glassRimAccentRgb

        val key = "holo|${activePalette.id}|${r.width().toInt()}|${r.height().toInt()}"
        if (key != glassShaderKey || cachedGlassFillShader == null) {
            glassShaderKey = key
            // Keep text legible over busy wallpapers.
            cachedGlassFillShader = LinearGradient(
                0f, 0f, r.width(), r.height(),
                intArrayOf(
                    Color.argb(202, topRgb.first, topRgb.second, topRgb.third),
                    Color.argb(184, midRgb.first, midRgb.second, midRgb.third),
                    Color.argb(210, botRgb.first, botRgb.second, botRgb.third)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            cachedGlassRimShader = LinearGradient(
                0f, 0f, r.width(), r.height(),
                intArrayOf(
                    Color.argb(215, 56, 189, 248),
                    Color.argb(135, rimRgb.first, rimRgb.second, rimRgb.third),
                    Color.argb(215, 56, 189, 248)
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }

        val alphaInt = (q * 255f).toInt().coerceIn(0, 255)
        val cut = dp(18f).coerceAtMost(minOf(r.width(), r.height()) * 0.25f)
        canvas.save()
        canvas.translate(r.left, r.top)
        val w = r.width()
        val h = r.height()

        // Chamfered holographic octagon frame instead of generic opaque box
        tmpPath.reset()
        tmpPath.moveTo(cut, 0f); tmpPath.lineTo(w - cut, 0f); tmpPath.lineTo(w, cut)
        tmpPath.lineTo(w, h - cut); tmpPath.lineTo(w - cut, h); tmpPath.lineTo(cut, h)
        tmpPath.lineTo(0f, h - cut); tmpPath.lineTo(0f, cut); tmpPath.close()

        glassFillPaint.shader = cachedGlassFillShader
        glassFillPaint.alpha = alphaInt
        canvas.drawPath(tmpPath, glassFillPaint)
        glassFillPaint.shader = null
        glassFillPaint.alpha = 255

        // Subtle sci-fi holographic scanlines
        canvas.save()
        canvas.clipPath(tmpPath)
        dividerPaint.color = Color.argb((18 * q).toInt(), 56, 189, 248)
        dividerPaint.strokeWidth = dp(0.6f)
        var sy = dp(6f)
        while (sy < h) {
            canvas.drawLine(0f, sy, w, sy, dividerPaint)
            sy += dp(6f)
        }
        canvas.restore()

        // Outer holographic glow rim + crisp cyan edge
        pass1Glow.color = Color.argb((58 * q).toInt(), 56, 189, 248)
        pass1Glow.strokeWidth = dp(4.5f)
        canvas.drawPath(tmpPath, pass1Glow)
        glassRimPaint.shader = cachedGlassRimShader
        glassRimPaint.alpha = alphaInt
        glassRimPaint.strokeWidth = dp(1.25f)
        canvas.drawPath(tmpPath, glassRimPaint)

        // Glowing corner accent brackets on chamfer edges
        glassRimPaint.shader = null
        glassRimPaint.color = Color.argb((210 * q).toInt(), 56, 189, 248)
        glassRimPaint.strokeWidth = dp(2.0f)
        val brk = dp(14f)
        canvas.drawLine(cut, 0f, cut + brk, 0f, glassRimPaint)
        canvas.drawLine(w - cut - brk, 0f, w - cut, 0f, glassRimPaint)
        canvas.drawLine(cut, h, cut + brk, h, glassRimPaint)
        canvas.drawLine(w - cut - brk, h, w - cut, h, glassRimPaint)

        glassRimPaint.alpha = 255
        canvas.restore()
    }

    private var cachedPhotoScrimKey: String = ""
    private var cachedPhotoScrimShader: Shader? = null

    private fun drawApplePhotoFrame(canvas: Canvas, dst: RectF, d: HoloDossier, q: Float) {
        val corner = dp(18f)
        fillSoft.color = Color.argb((95 * q).toInt(), 10, 14, 22)
        canvas.drawRoundRect(dst, corner, corner, fillSoft)

        val bmp = loadedPhotos.getOrNull(activePhotoIndex) ?: loadedPhotos.firstOrNull { it != null }
        if (bmp != null) {
            canvas.save()
            tmpPath.reset()
            tmpPath.addRoundRect(dst, corner, corner, Path.Direction.CW)
            canvas.clipPath(tmpPath)

            val baseScale = maxOf(dst.width() / bmp.width.toFloat(), dst.height() / bmp.height.toFloat())
            val s = baseScale * photoZoom
            val sw = bmp.width * s
            val sh = bmp.height * s
            val left = dst.centerX() - sw * 0.5f + photoPanX
            val top = dst.top + (dst.height() - sh) * 0.22f + photoPanY // keeps portraits well-framed
            bitmapPaint.alpha = (248 * q).toInt()
            canvas.drawBitmap(bmp, null, RectF(left, top, left + sw, top + sh), bitmapPaint)

            // Cached bottom scrim shader (zero per-frame LinearGradient allocations during drag/zoom)
            val scrimKey = "${dst.bottom.toInt()}|${dp(44f).toInt()}"
            if (scrimKey != cachedPhotoScrimKey || cachedPhotoScrimShader == null) {
                cachedPhotoScrimKey = scrimKey
                cachedPhotoScrimShader = LinearGradient(
                    0f, dst.bottom, 0f, dst.bottom - dp(44f),
                    intArrayOf(Color.argb(125, 8, 10, 16), Color.TRANSPARENT),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            fillSoft.shader = cachedPhotoScrimShader
            fillSoft.alpha = (q * 255f).toInt().coerceIn(0, 255)
            canvas.drawRect(dst, fillSoft)
            fillSoft.shader = null
            fillSoft.alpha = 255
            canvas.restore()
        } else {
            eyebrowPaint.textAlign = Paint.Align.CENTER
            eyebrowPaint.alpha = (160 * q).toInt()
            canvas.drawText("Loading photo…", dst.centerX(), dst.centerY() + dp(4f), eyebrowPaint)
            eyebrowPaint.textAlign = Paint.Align.LEFT
        }

        glassRimPaint.color = Color.argb((65 * q).toInt(), 255, 255, 255)
        glassRimPaint.strokeWidth = dp(0.8f)
        canvas.drawRoundRect(dst, corner, corner, glassRimPaint)

        val imgCaption = d.photos.getOrNull(activePhotoIndex)?.caption.orEmpty()
        if (imgCaption.isNotBlank()) {
            statKeyPaint.color = Color.argb((215 * q).toInt(), 241, 245, 249)
            statKeyPaint.textSize = sp(9.5f)
            canvas.drawText(imgCaption.take(44), dst.left + dp(12f), dst.bottom - dp(10f), statKeyPaint)
            statKeyPaint.textSize = sp(9f)
        }
    }

    /**
     * Translucent cyan wireframe blueprint optics inspired by the user's holographic armor image:
     * fine radial reticle arcs, coordinate hairlines, floating numeric telemetry (e.g. `MAG 2.2X · -502`),
     * activated cleanly when the user taps `Zoom` or zooms in with a pinch/double-tap.
     */
    private fun drawHolographicBlueprintLens(canvas: Canvas, dst: RectF, q: Float) {
        val cx = dst.centerX()
        val cy = dst.centerY()
        val r = min(dst.width(), dst.height()) * 0.28f

        canvas.save()
        tmpPath.reset()
        tmpPath.addRoundRect(dst, dp(18f), dp(18f), Path.Direction.CW)
        canvas.clipPath(tmpPath)

        // Subtle fine schematic crosshairs
        dividerPaint.color = Color.argb((75 * q).toInt(), 56, 189, 248)
        dividerPaint.strokeWidth = dp(0.75f)
        canvas.drawLine(dst.left + dp(12f), cy, cx - r - dp(8f), cy, dividerPaint)
        canvas.drawLine(cx + r + dp(8f), cy, dst.right - dp(12f), cy, dividerPaint)
        canvas.drawLine(cx, dst.top + dp(12f), cx, cy - r - dp(8f), dividerPaint)
        canvas.drawLine(cx, cy + r + dp(8f), cx, dst.bottom - dp(12f), dividerPaint)

        // Rotating concentric wireframe reticle rings (3-pass crisp glow)
        pass1Glow.color = Color.argb((52 * q).toInt(), 56, 189, 248)
        pass1Glow.strokeWidth = dp(4.5f)
        pass3Core.color = Color.argb((190 * q).toInt(), 125, 211, 252)
        pass3Core.strokeWidth = dp(1.2f)
        canvas.drawCircle(cx, cy, r, pass1Glow)
        canvas.drawCircle(cx, cy, r, pass3Core)

        arcTickPaint.color = Color.argb((165 * q).toInt(), 56, 189, 248)
        canvas.save()
        canvas.rotate(spinDeg * 0.7f, cx, cy)
        canvas.drawCircle(cx, cy, r + dp(10f), arcTickPaint)
        canvas.restore()

        canvas.save()
        canvas.rotate(-spinDeg * 0.4f, cx, cy)
        canvas.drawArc(
            RectF(cx - r * 0.62f, cy - r * 0.62f, cx + r * 0.62f, cy + r * 0.62f),
            0f, 120f, false, pass3Core
        )
        canvas.drawArc(
            RectF(cx - r * 0.62f, cy - r * 0.62f, cx + r * 0.62f, cy + r * 0.62f),
            180f, 100f, false, pass3Core
        )
        canvas.restore()

        // Floating optical telemetry leader line (`MAG 2.2X · -XXX`)
        val leaderX = cx + r * 0.72f
        val leaderY = cy - r * 0.72f
        val endX = min(dst.right - dp(12f), leaderX + dp(46f))
        val endY = maxOf(dst.top + dp(20f), leaderY - dp(12f))
        dividerPaint.color = Color.argb((165 * q).toInt(), 125, 211, 252)
        canvas.drawLine(leaderX, leaderY, endX - dp(20f), endY, dividerPaint)
        canvas.drawLine(endX - dp(20f), endY, endX, endY, dividerPaint)
        calloutTitlePaint.color = Color.argb((235 * q).toInt(), 224, 242, 254)
        val zoomTag = String.format(Locale.US, "%.1f×", photoZoom)
        canvas.drawText("OPTIC $zoomTag", endX - dp(68f), endY - dp(4f), calloutTitlePaint)

        // Small offset index readout matching Image 1's floating numeric callout
        val panCode = (photoPanX.toInt() - 502)
        calloutTitlePaint.color = Color.argb((175 * q).toInt(), 125, 211, 252)
        canvas.drawText("$panCode", dst.left + dp(12f), dst.top + dp(20f), calloutTitlePaint)
        canvas.restore()
    }

    private fun drawAppleCapsuleButton(
        canvas: Canvas,
        r: RectF,
        label: String,
        highlighted: Boolean,
        pressed: Boolean,
        q: Float
    ) {
        val scale = if (pressed) 0.94f else 1.0f
        canvas.save()
        canvas.scale(scale, scale, r.centerX(), r.centerY())
        val rimRgb = activePalette.glassRimAccentRgb
        val alphaBg = when {
            pressed -> 100
            highlighted -> 84
            else -> 44
        }
        fillSoft.color = if (highlighted) Color.argb((alphaBg * q).toInt(), rimRgb.first, rimRgb.second, rimRgb.third)
        else Color.argb((alphaBg * q).toInt(), 255, 255, 255)
        canvas.drawRoundRect(r, r.height() * 0.5f, r.height() * 0.5f, fillSoft)

        glassRimPaint.color = if (highlighted) Color.argb((165 * q).toInt(), rimRgb.first, rimRgb.second, rimRgb.third)
        else Color.argb((72 * q).toInt(), 255, 255, 255)
        glassRimPaint.strokeWidth = dp(0.75f)
        canvas.drawRoundRect(r, r.height() * 0.5f, r.height() * 0.5f, glassRimPaint)

        pillTextPaint.color = if (highlighted) Color.argb((252 * q).toInt(), 255, 255, 255)
        else Color.argb((242 * q).toInt(), 255, 255, 255)
        pillTextPaint.textSize = if (label.length == 1 && label != "✕") sp(17f) else sp(11.2f)
        val ty = r.centerY() - (pillTextPaint.descent() + pillTextPaint.ascent()) * 0.5f
        canvas.drawText(label, r.centerX(), ty, pillTextPaint)
        canvas.restore()
    }

    private fun drawAppleStopPill(canvas: Canvas, r: RectF, pressed: Boolean, q: Float) {
        val scale = if (pressed) 0.94f else 1.0f
        canvas.save()
        canvas.scale(scale, scale, r.centerX(), r.centerY())
        fillSoft.color = Color.argb(((if (pressed) 95 else 54) * q).toInt(), 251, 113, 133)
        canvas.drawRoundRect(r, r.height() * 0.5f, r.height() * 0.5f, fillSoft)
        glassRimPaint.color = Color.argb((115 * q).toInt(), 253, 164, 175)
        glassRimPaint.strokeWidth = dp(0.75f)
        canvas.drawRoundRect(r, r.height() * 0.5f, r.height() * 0.5f, glassRimPaint)
        pillTextPaint.color = Color.argb((250 * q).toInt(), 255, 228, 230)
        pillTextPaint.textSize = sp(11.2f)
        val ty = r.centerY() - (pillTextPaint.descent() + pillTextPaint.ascent()) * 0.5f
        canvas.drawText("■ Stop", r.centerX(), ty, pillTextPaint)
        canvas.restore()
    }

    private fun drawAnnotationLayer(
        canvas: Canvas,
        bounds: RectF,
        marks: List<HoloMark>,
        progressRaw: Float,
        isFullScreen: Boolean
    ) {
        val p = progressRaw.coerceIn(0f, 1f)
        for (m in marks) {
            val cx = bounds.left + (m.x / 1000f) * bounds.width()
            val cy = bounds.top + (m.y / 1000f) * bounds.height()
            val cx2 = bounds.left + (m.x2 / 1000f) * bounds.width()
            val cy2 = bounds.top + (m.y2 / 1000f) * bounds.height()
            val coreColor = Color.parseColor(m.tone.coreHex)
            val glowColor = Color.parseColor(m.tone.glowHex)
            pass1Glow.color = glowColor
            pass3Core.color = coreColor

            when (m.kind) {
                "ring", "spotlight" -> {
                    val baseR = (m.r / 1000f) * min(bounds.width(), bounds.height()) * (if (isFullScreen) 0.85f else 1.25f)
                    val radius = baseR.coerceIn(dp(16f), dp(82f)) * (0.65f + 0.35f * p) + dp(pulsePhase * 4f)
                    if (m.kind == "spotlight") {
                        fillSoft.color = Color.argb(38, Color.red(coreColor), Color.green(coreColor), Color.blue(coreColor))
                        canvas.drawCircle(cx, cy, radius, fillSoft)
                    }
                    canvas.drawCircle(cx, cy, radius, pass1Glow)
                    canvas.drawCircle(cx, cy, radius, pass2Halo)
                    canvas.drawCircle(cx, cy, radius, pass3Core)

                    arcTickPaint.color = Color.argb((195 * p).toInt(), Color.red(coreColor), Color.green(coreColor), Color.blue(coreColor))
                    canvas.save()
                    canvas.rotate(spinDeg * 0.6f, cx, cy)
                    canvas.drawCircle(cx, cy, radius + dp(7f), arcTickPaint)
                    canvas.restore()

                    if (m.title.isNotBlank()) {
                        drawTinyCalloutTag(canvas, bounds, cx, cy - radius - dp(12f), m.title, m.detail, m.tone, p)
                    }
                }
                "box" -> {
                    val bw = (m.w / 1000f) * bounds.width()
                    val bh = (m.h / 1000f) * bounds.height()
                    tmpRect.set(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f)
                    fillSoft.color = Color.argb((30 * p).toInt(), Color.red(coreColor), Color.green(coreColor), Color.blue(coreColor))
                    canvas.drawRoundRect(tmpRect, dp(12f), dp(12f), fillSoft)
                    canvas.drawRoundRect(tmpRect, dp(12f), dp(12f), pass1Glow)
                    canvas.drawRoundRect(tmpRect, dp(12f), dp(12f), pass2Halo)
                    canvas.drawRoundRect(tmpRect, dp(12f), dp(12f), pass3Core)
                    if (m.title.isNotBlank()) {
                        drawTinyCalloutTag(canvas, bounds, tmpRect.centerX(), tmpRect.top - dp(12f), m.title, m.detail, m.tone, p)
                    }
                }
                "arrow", "line" -> {
                    val midX = (cx + cx2) * 0.5f
                    val midY = (cy + cy2) * 0.5f - dp(22f)
                    tmpPath.reset()
                    tmpPath.moveTo(cx, cy)
                    tmpPath.quadTo(midX, midY, cx2, cy2)
                    pathMeasure.setPath(tmpPath, false)
                    segPath.reset()
                    pathMeasure.getSegment(0f, pathMeasure.length * p, segPath, true)
                    canvas.drawPath(segPath, pass1Glow)
                    canvas.drawPath(segPath, pass2Halo)
                    canvas.drawPath(segPath, pass3Core)
                    if (m.kind == "arrow" && p > 0.7f) {
                        val angle = atan2((cy2 - midY).toDouble(), (cx2 - midX).toDouble())
                        val head = dp(10f)
                        val ax1 = cx2 - head * cos(angle - 0.5).toFloat()
                        val ay1 = cy2 - head * sin(angle - 0.5).toFloat()
                        val ax2 = cx2 - head * cos(angle + 0.5).toFloat()
                        val ay2 = cy2 - head * sin(angle + 0.5).toFloat()
                        tmpPath.reset()
                        tmpPath.moveTo(ax1, ay1); tmpPath.lineTo(cx2, cy2); tmpPath.lineTo(ax2, ay2)
                        canvas.drawPath(tmpPath, pass2Halo)
                        canvas.drawPath(tmpPath, pass3Core)
                    }
                    if (m.title.isNotBlank()) {
                        drawTinyCalloutTag(canvas, bounds, cx, cy - dp(10f), m.title, m.detail, m.tone, p)
                    }
                }
                "badge" -> {
                    val r = dp(13f) * (0.7f + 0.3f * p)
                    fillSoft.color = Color.parseColor("#E6061224")
                    canvas.drawCircle(cx, cy, r + dp(2f), fillSoft)
                    fillSoft.color = coreColor
                    canvas.drawCircle(cx, cy, r, fillSoft)
                    pillTextPaint.color = Color.parseColor("#04101E")
                    pillTextPaint.textSize = sp(11f)
                    canvas.drawText(if (m.number > 0) m.number.toString() else "!", cx, cy + dp(4f), pillTextPaint)
                }
                "label", "stat" -> drawTinyCalloutTag(canvas, bounds, cx, cy, m.title, m.detail, m.tone, p)
            }
        }

        if (pointerX.isFinite() && pointerY.isFinite()) {
            val tx = bounds.left + pointerX * bounds.width()
            val ty = bounds.top + pointerY * bounds.height()
            val sx = if (prevPointerX.isFinite()) bounds.left + prevPointerX * bounds.width() else bounds.right - dp(24f)
            val sy = if (prevPointerY.isFinite()) bounds.top + prevPointerY * bounds.height() else bounds.bottom - dp(24f)
            val dx = tx - sx
            val dy = ty - sy
            val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
            val lift = min(dist * 0.22f, dp(42f))
            val c1x = sx + 0.35f * dx - (dy / dist) * lift
            val c1y = sy + 0.35f * dy + (dx / dist) * lift
            val u = 1f - p
            val px = u * u * sx + 2f * u * p * c1x + p * p * tx
            val py = u * u * sy + 2f * u * p * c1y + p * p * ty
            fillSoft.color = Color.parseColor("#6638BDF8")
            canvas.drawCircle(px, py, dp(10f), fillSoft)
            fillSoft.color = Color.parseColor("#E0F2FE")
            canvas.drawCircle(px, py, dp(4.2f), fillSoft)
        }
    }

    private fun drawTinyCalloutTag(
        canvas: Canvas,
        bounds: RectF,
        anchorX: Float,
        anchorY: Float,
        title: String,
        detail: String,
        tone: HoloTone,
        p: Float
    ) {
        val toneCol = Color.parseColor(tone.coreHex)
        calloutTitlePaint.color = Color.argb((255 * p).toInt(), Color.red(toneCol), Color.green(toneCol), Color.blue(toneCol))
        val tStr = title.uppercase(Locale.US).take(26)
        val dStr = detail.take(36)
        val tw = calloutTitlePaint.measureText(tStr)
        val dw = if (dStr.isNotBlank()) calloutDetailPaint.measureText(dStr) else 0f
        val boxW = (maxOf(tw, dw) + dp(20f)).coerceAtMost(bounds.width() - dp(16f))
        val boxH = if (dStr.isNotBlank()) dp(40f) else dp(24f)

        val left = (anchorX - boxW * 0.5f).coerceIn(bounds.left + dp(8f), maxOf(bounds.left + dp(8f), bounds.right - boxW - dp(8f)))
        val top = (anchorY - boxH * 0.5f).coerceIn(bounds.top + dp(8f), maxOf(bounds.top + dp(8f), bounds.bottom - boxH - dp(8f)))
        tmpRect.set(left, top, left + boxW, top + boxH)

        fillSoft.color = Color.argb((212 * p).toInt(), 16, 20, 30)
        canvas.drawRoundRect(tmpRect, dp(10f), dp(10f), fillSoft)
        glassRimPaint.color = Color.argb((190 * p).toInt(), Color.red(toneCol), Color.green(toneCol), Color.blue(toneCol))
        glassRimPaint.strokeWidth = dp(1f)
        canvas.drawRoundRect(tmpRect, dp(10f), dp(10f), glassRimPaint)

        canvas.drawText(tStr, left + dp(10f), top + dp(16f), calloutTitlePaint)
        if (dStr.isNotBlank()) {
            calloutDetailPaint.alpha = (245 * p).toInt()
            canvas.drawText(dStr, left + dp(10f), top + dp(31f), calloutDetailPaint)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private companion object {
        const val MIN_CARD_SCALE = 0.62f
        const val MAX_CARD_SCALE = 1.85f
    }
}
