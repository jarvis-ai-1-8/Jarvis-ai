package ai.skydive.agent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import android.view.Choreographer
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.service.VoiceOrbState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Unified Blender 4.5.17 LTS (Cycles + AgX) 3D Companion Engine for ALL 6 DeepDive companions:
 *   - aura         : Pearl ceramic-glass bot with floating ion halo ring & titanium ear-fins
 *   - winged_visor : Cyber-falcon floating visor with 3-tier swept articulated airfoil wings
 *   - aero         : Matte-slate & solar-amber explorer drone with telemetry rabbit-ear antennas
 *   - nova         : Cream porcelain cat-ear companion with rose-gold bell & curved spirit tail
 *   - lumi         : Cosmic crystal nebula orb inside twin gold astrolabe rings & moon-gems
 *   - pulse        : Carbon-titanium hover mecha with samurai horns & hexagonal reactor core
 *
 * Professionalism & Pet-Physics Laws:
 * - Zero whole-body speaking vibration/pumping/sucking! When SPEAKING, every companion holds
 *   calmly on its ray-traced idle frame 0 while ONLY its pixel-locked live RMS neon equalizer
 *   mouth animates seamlessly inside the anti-reflective obsidian glass visor.
 * - Distinct per-character ambient aura waves, thinking radar/thought-dots/thruster flames,
 *   double-tap 360° celebratory spin + themed particle burst (hearts / stars / sparkles),
 *   drag shake-to-dizzy comedy reaction, sleep Zzz when paused, and smooth 3D Y-axis switch flip.
 */
class JarvisRobotView(context: Context) : View(context) {

    data class CompanionSpec(
        val id: String,
        val accentA: Int,
        val accentB: Int,
        val eqColor: Int,
        val maskColor: Int,
        val sparkleColorA: Int,
        val sparkleColorB: Int,
        val mouthX: Float,
        val mouthY: Float,
        val maskHW: Float,
        val maskHH: Float,
        val eqYOffset: Float,
        val eqScale: Float,
        val eqBars: Int,
        val doubleTapWord: String,
        val doubleTapParticleKind: Int, // 0=sparkle, 2=pink heart
        val hasThrusterFlame: Boolean = false,
        val hasDualRadarThink: Boolean = false,
        val hasThoughtDotsThink: Boolean = false
    )

    companion object {
        // Every mouth coordinate is pixel-measured directly from frame 0 of assets/<id>/<id>_idle.webp
        // and visually verified via all6_mouth_proof.png (zero eye overlap, zero smile peek!).
        val COMPANION_SPECS: Map<String, CompanionSpec> = mapOf(
            "aura" to CompanionSpec(
                id = "aura",
                accentA = 0xFF00D8FF.toInt(),
                accentB = 0xFF8B5CF6.toInt(),
                eqColor = 0xFF38F9FF.toInt(),
                maskColor = 0xFF010205.toInt(),
                sparkleColorA = 0xFF00E5FF.toInt(),
                sparkleColorB = 0xFFA78BFA.toInt(),
                mouthX = 0.010f, mouthY = -0.129f,
                maskHW = 0.041f, maskHH = 0.017f,
                eqYOffset = 0.008f, eqScale = 0.56f, eqBars = 5,
                doubleTapWord = "Woohoo!", doubleTapParticleKind = 0
            ),
            "winged_visor" to CompanionSpec(
                id = "winged_visor",
                accentA = 0xFF00E5FF.toInt(),
                accentB = 0xFF3B82F6.toInt(),
                eqColor = 0xFF00E5FF.toInt(),
                maskColor = 0xFF02040A.toInt(),
                sparkleColorA = 0xFF38F9FF.toInt(),
                sparkleColorB = 0xFF60A5FA.toInt(),
                mouthX = 0.014f, mouthY = 0.010f,
                maskHW = 0.039f, maskHH = 0.015f,
                eqYOffset = 0.006f, eqScale = 0.54f, eqBars = 5,
                doubleTapWord = "Let's fly!", doubleTapParticleKind = 0,
                hasDualRadarThink = true
            ),
            "aero" to CompanionSpec(
                id = "aero",
                accentA = 0xFFFFB020.toInt(),
                accentB = 0xFFFF6B18.toInt(),
                eqColor = 0xFFFFC84D.toInt(),
                maskColor = 0xFF02040A.toInt(),
                sparkleColorA = 0xFFFFD84D.toInt(),
                sparkleColorB = 0xFFFF7A18.toInt(),
                mouthX = 0.004f, mouthY = -0.090f,
                maskHW = 0.039f, maskHH = 0.016f,
                eqYOffset = 0.006f, eqScale = 0.54f, eqBars = 5,
                doubleTapWord = "Boop!", doubleTapParticleKind = 0,
                hasThoughtDotsThink = true
            ),
            "nova" to CompanionSpec(
                id = "nova",
                accentA = 0xFFFF78B8.toInt(),
                accentB = 0xFFC084FC.toInt(),
                eqColor = 0xFFFF82C6.toInt(),
                maskColor = 0xFF07040C.toInt(),
                sparkleColorA = 0xFFFF8AC6.toInt(),
                sparkleColorB = 0xFFFDE68A.toInt(),
                mouthX = 0.021f, mouthY = -0.094f,
                maskHW = 0.036f, maskHH = 0.016f,
                eqYOffset = 0.006f, eqScale = 0.50f, eqBars = 5,
                doubleTapWord = "Yay!", doubleTapParticleKind = 2,
                hasThoughtDotsThink = true
            ),
            "lumi" to CompanionSpec(
                id = "lumi",
                accentA = 0xFF38F9FF.toInt(),
                accentB = 0xFFC084FC.toInt(),
                eqColor = 0xFF38F9FF.toInt(),
                maskColor = 0xFF03030F.toInt(),
                sparkleColorA = 0xFFFDE047.toInt(),
                sparkleColorB = 0xFF38F9FF.toInt(),
                mouthX = 0.018f, mouthY = 0.055f,
                maskHW = 0.039f, maskHH = 0.016f,
                eqYOffset = 0.004f, eqScale = 0.50f, eqBars = 5,
                doubleTapWord = "Sparkle!", doubleTapParticleKind = 0,
                hasDualRadarThink = true
            ),
            "pulse" to CompanionSpec(
                id = "pulse",
                accentA = 0xFF00F5FF.toInt(),
                accentB = 0xFFFF3B6B.toInt(),
                eqColor = 0xFF00F5FF.toInt(),
                maskColor = 0xFF02040C.toInt(),
                sparkleColorA = 0xFF00F5FF.toInt(),
                sparkleColorB = 0xFFFF3B6B.toInt(),
                mouthX = 0.000f, mouthY = -0.127f,
                maskHW = 0.044f, maskHH = 0.015f,
                eqYOffset = 0.004f, eqScale = 0.58f, eqBars = 7,
                doubleTapWord = "BOOM!", doubleTapParticleKind = 0,
                hasThrusterFlame = true
            )
        )

        private val SHEET_SPECS: List<Pair<String, Int>> = listOf(
            "idle" to 16,
            "happy" to 12,
            "wave" to 12,
            "listen" to 12,
            "think" to 12
        )

        // Keep 512x512 Cycles+AgX HD hero stills for EVERY state (idle/listen/think/happy/wave) so
        // large Home (256dp) & Live-Call (276dp) screens stay RAZOR-SHARP 100% of the time (~1.5MB RAM/char)!
        private val heroCache by lazy { LruCache<String, Bitmap>(24) }
        private val HERO_STATES = listOf("idle", "listen", "think", "happy", "wave")
        private val decodeLock = Any()

        private fun heroKey(id: String, state: String) = "$id:$state"

        private fun normalizeId(id: String): String {
            val clean = id.trim().lowercase()
            return if (COMPANION_SPECS.containsKey(clean)) clean else "aura"
        }

        // Keep at most 2 companions' decoded sprite strips in RAM (lean on mobile devices, no manual recycle races).
        private val sheetCache by lazy { LruCache<String, Map<String, Pair<Bitmap, Int>>>(2) }

        internal suspend fun warmAura(context: Context): Boolean = warmCharacter(context, "aura") != null

        internal suspend fun warmCharacter(context: Context, id: String): Bitmap? {
            val cid = normalizeId(id)
            val assets = context.applicationContext.assets
            return withContext(Dispatchers.IO) {
                synchronized(decodeLock) {
                    for (st in HERO_STATES) {
                        val hk = heroKey(cid, st)
                        if (heroCache.get(hk)?.isRecycled != false) {
                            val assetPath = if (st == "idle") "$cid/${cid}_hero.webp" else "$cid/${cid}_hero_$st.webp"
                            runCatching {
                                assets.open(assetPath).use { ins ->
                                    BitmapFactory.decodeStream(ins)?.also { bmp ->
                                        bmp.prepareToDraw()
                                        heroCache.put(hk, bmp)
                                    }
                                }
                            }
                        }
                    }
                    val existing = sheetCache.get(cid)
                    if (existing != null && existing["idle"]?.first?.isRecycled == false) {
                        return@withContext heroCache.get(heroKey(cid, "idle")) ?: existing["idle"]?.first
                    }
                    val map = HashMap<String, Pair<Bitmap, Int>>(SHEET_SPECS.size)
                    for ((state, count) in SHEET_SPECS) {
                        runCatching {
                            assets.open("$cid/${cid}_$state.webp").use { ins ->
                                BitmapFactory.decodeStream(ins)?.also { bmp ->
                                    bmp.prepareToDraw()
                                    map[state] = bmp to count
                                }
                            }
                        }
                    }
                    if (map.isNotEmpty()) {
                        sheetCache.put(cid, map)
                    }
                    heroCache.get(heroKey(cid, "idle")) ?: map["idle"]?.first
                }
            }
        }

        internal fun computeSpeakingScale(
            orbState: VoiceOrbState,
            smoothVoiceAmp: Float,
            breatheWave: Float,
            isLoadingProgress: Boolean = false
        ): Float {
            // Professionalism rule: body stays calm & rock-steady while speaking.
            // Only the mouth/equalizer animates with voice loudness — never pump the whole body!
            val subtleBreathe = breatheWave * 0.008f
            return when {
                isLoadingProgress -> (1.02f + subtleBreathe)
                orbState == VoiceOrbState.SPEAKING -> (1.012f + subtleBreathe * 0.7f)
                orbState == VoiceOrbState.LISTENING -> (1.01f + subtleBreathe)
                orbState == VoiceOrbState.THINKING -> (1.01f + subtleBreathe)
                else -> (1.0f + breatheWave * 0.01f)
            }
        }

        internal fun computeProgressSweepDeg(percent: Int?): Float =
            percent?.coerceIn(0, 100)?.let { 360f * (it / 100f) } ?: 0f
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        setWillNotDraw(false)
    }

    private var characterId = "aura"
    private var activeSheets: Map<String, Pair<Bitmap, Int>>? = null
    private var decodeJob: Job? = null
    private var tempMood: String = ""
    private var tempMoodUntilSec: Float = 0f
    private var switchScaleX: Float = 1f
    private var switchAnimator: ValueAnimator? = null
    private var spinDegCelebrate: Float = 0f
    private var spinAnimator: ValueAnimator? = null

    private var lastLeanSign = 0
    private var shakeFlipCount = 0
    private var lastShakeAtSec = 0f
    private var lastIdleTrickAtSec = 6.5f
    private var activeIdleTrick = 0 // 0=none, 1=mini-hop, 2=peek-tilt

    // Fixed particle pool (sparkles / Zzz / pink hearts) — zero per-frame allocations!
    private val pCount = 14
    private val pX = FloatArray(pCount)
    private val pY = FloatArray(pCount)
    private val pVX = FloatArray(pCount)
    private val pVY = FloatArray(pCount)
    private val pLife = FloatArray(pCount)
    private val pMax = FloatArray(pCount)
    private val pKind = IntArray(pCount) // 0=sparkle, 1=Z, 2=heart
    private var pNext = 0
    private var nextSleepZSec = 0f

    private val density = resources.displayMetrics.density
    private val srcRect = Rect()
    private val drawRect = RectF()
    private val tmpRect = RectF()
    private val sparklePath = Path()
    private val zPath = Path()
    private val heartPath = Path()

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val eqBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val eyeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val haloArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val progressTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(60, 148, 163, 184)
    }
    private val visorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val jewelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val jewelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#E60D1526")
        strokeWidth = 1.5f * density
    }
    private val chipMetrics = Paint.FontMetrics()
    private val chipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chipTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private var mode: AgentMode = AgentMode.ACT
    private var orbState: VoiceOrbState = VoiceOrbState.IDLE
    private var targetMicRms: Float = 0f
    private var targetSpeakAmp: Float = 0f
    private var deepProgressPercent: Int? = null
    private var deepProgressLabel: String = ""
    private var smoothProgressPercent: Float = 0f

    private var smoothAudioLevel: Float = 0f
    private var smoothScale: Float = 1.0f
    private var smoothSwayDeg: Float = 0f
    private var dragLean: Float = 0f
    var minimalFloating = false
    private var showStatusJewel: Boolean = true
    private var animationActive: Boolean = false

    private var loopTimeSec: Float = 0f
    private var lastFrameNanos: Long = 0L
    private var frameScheduled: Boolean = false
    private var tapBounce: Float = 0f
    private var greetProgress: Float = 0f
    private var greetText: String = "Hi!"
    private var quitProgress: Float = 0f
    private var bounceAnimator: ValueAnimator? = null
    private var greetAnimator: ValueAnimator? = null
    private var quitAnimator: ValueAnimator? = null

    private fun preloadCharacter() {
        decodeJob?.cancel()
        val cid = characterId
        val cached = sheetCache.get(cid)
        if (cached != null && cached["idle"]?.first?.isRecycled == false) {
            activeSheets = cached
            return
        }
        activeSheets = null
        if (!isAttachedToWindow) return
        decodeJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            val bmp = warmCharacter(context, cid)
            if (bmp != null && characterId == cid) {
                activeSheets = sheetCache.get(cid)
                scheduleNextFrame()
                invalidate()
            }
        }
    }

    private fun spawnParticle(kind: Int, nx: Float, ny: Float, vx: Float, vy: Float, life: Float) {
        val i = pNext
        pNext = (pNext + 1) % pCount
        pKind[i] = kind
        pX[i] = nx
        pY[i] = ny
        pVX[i] = vx
        pVY[i] = vy
        pLife[i] = life
        pMax[i] = life
    }

    private fun burstParticles(count: Int = 6, kind: Int = 0) {
        for (k in 0 until count) {
            val ang = (k.toFloat() / count) * 2f * PI.toFloat() + (loopTimeSec % 0.7f)
            val spd = 0.42f + (k % 3) * 0.16f
            spawnParticle(kind, cos(ang) * 0.24f, sin(ang) * 0.24f - 0.12f, cos(ang) * spd, sin(ang) * spd - 0.20f, 0.78f + (k % 2) * 0.22f)
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (!animationActive || !isAttachedToWindow || windowVisibility != VISIBLE) return
            if (!isShown) {
                Choreographer.getInstance().postFrameCallbackDelayed(this, 64L)
                frameScheduled = true
                return
            }
            val dt = if (lastFrameNanos == 0L) 0.016f else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
            lastFrameNanos = frameTimeNanos
            loopTimeSec += dt

            val loading = deepProgressPercent != null
            if (loading) {
                val target = (deepProgressPercent ?: 0).toFloat()
                smoothProgressPercent += (target - smoothProgressPercent) * (1f - exp(-dt * 12f))
            } else {
                smoothProgressPercent = 0f
            }

            val rawLevel = when {
                mode == AgentMode.PAUSE -> 0f
                orbState == VoiceOrbState.SPEAKING -> {
                    val synthPulse = 0.28f + 0.22f * abs(sin(loopTimeSec * 8.6f)) + 0.14f * abs(sin(loopTimeSec * 14.1f))
                    maxOf(targetSpeakAmp, synthPulse)
                }
                orbState == VoiceOrbState.LISTENING -> targetMicRms
                else -> 0f
            }.coerceIn(0f, 1f)
            smoothAudioLevel += (rawLevel - smoothAudioLevel) * (1f - exp(-dt * 18f))

            val breathe = sin(loopTimeSec * 2.1f)
            val desiredScale = if (mode == AgentMode.PAUSE) 0.96f else computeSpeakingScale(orbState, smoothAudioLevel, breathe, loading)
            smoothScale += (desiredScale - smoothScale) * (1f - exp(-dt * 11f))

            val desiredSway = when {
                mode == AgentMode.PAUSE -> 0f
                loopTimeSec < tempMoodUntilSec && tempMood == "dizzy" -> sin(loopTimeSec * 16f) * 9.5f
                orbState == VoiceOrbState.SPEAKING -> sin(loopTimeSec * 1.15f) * 1.15f // calm dignified sway — NO voice shake!
                orbState == VoiceOrbState.LISTENING -> 2.2f + sin(loopTimeSec * 1.3f) * 0.9f
                orbState == VoiceOrbState.THINKING -> (if (characterId == "aero") -8.0f else -3.5f) + sin(loopTimeSec * 1.2f) * 1.8f
                activeIdleTrick == 2 -> sin(loopTimeSec * 4.5f) * 6.5f
                else -> sin(loopTimeSec * 0.95f) * 1.4f
            } + dragLean * 10.5f
            smoothSwayDeg += (desiredSway - smoothSwayDeg) * (1f - exp(-dt * 9f))

            // Step particle pool
            for (i in 0 until pCount) {
                if (pLife[i] <= 0f) continue
                pLife[i] -= dt
                pX[i] += pVX[i] * dt
                pY[i] += pVY[i] * dt
                if (pKind[i] == 0 || pKind[i] == 2) {
                    pVX[i] *= exp(-dt * 2.2f)
                    pVY[i] *= exp(-dt * 2.2f)
                } else if (pKind[i] == 1) {
                    pX[i] += sin(loopTimeSec * 4f + i) * 0.08f * dt
                }
            }
            if (mode == AgentMode.PAUSE && loopTimeSec >= nextSleepZSec) {
                spawnParticle(1, 0.24f, -0.34f, 0.12f, -0.26f, 2.2f)
                nextSleepZSec = loopTimeSec + 1.4f
            }
            // Gentle spontaneous living-pet curiosity micro-tricks while idle
            if (mode != AgentMode.PAUSE && orbState == VoiceOrbState.IDLE && loopTimeSec >= lastIdleTrickAtSec) {
                activeIdleTrick = if (activeIdleTrick == 0) (if (((loopTimeSec * 10).toInt() % 2) == 0) 2 else 1) else 0
                lastIdleTrickAtSec = loopTimeSec + if (activeIdleTrick == 0) 7.5f else 1.4f
                if (activeIdleTrick == 1 && isShown) triggerTapBounce()
            } else if (orbState != VoiceOrbState.IDLE) {
                activeIdleTrick = 0
            }

            invalidate()
            scheduleNextFrame()
        }
    }

    private fun scheduleNextFrame() {
        if (frameScheduled || !animationActive || !isAttachedToWindow || windowVisibility != VISIBLE) return
        if (mode == AgentMode.PAUSE && quitProgress <= 0f) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun cancelFrameLoop() {
        if (frameScheduled) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            frameScheduled = false
        }
        lastFrameNanos = 0L
    }

    private fun stopAnimations() {
        cancelFrameLoop()
        bounceAnimator?.cancel()
        greetAnimator?.cancel()
        tapBounce = 0f
        greetProgress = 0f
    }

    fun setCharacter(newId: String) {
        val clean = normalizeId(newId)
        if (characterId != clean || activeSheets == null) {
            characterId = clean
            preloadCharacter()
            scheduleNextFrame()
            if (isShown && animationActive) triggerTapBounce()
            invalidate()
        }
    }

    /** Silky 3D Y-axis edge-flip transition when switching characters from the floating ‹ › arrows! */
    fun switchCharacterSmooth(newId: String, label: String = "") {
        val clean = normalizeId(newId)
        switchAnimator?.cancel()
        if (!isAttachedToWindow || !isShown) {
            setCharacter(clean)
            return
        }
        var swapped = false
        switchAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                if (p < 0.48f) {
                    switchScaleX = (1f - (p / 0.48f) * 0.94f).coerceAtLeast(0.06f)
                } else {
                    if (!swapped) {
                        swapped = true
                        characterId = clean
                        preloadCharacter()
                        val spec = COMPANION_SPECS[clean] ?: COMPANION_SPECS.getValue("aura")
                        burstParticles(6, spec.doubleTapParticleKind)
                        if (label.isNotBlank()) {
                            greetText = label
                            triggerGreetingWave(label)
                        }
                    }
                    val tIn = ((p - 0.48f) / 0.52f).coerceIn(0f, 1f)
                    switchScaleX = (0.06f + tIn * 0.94f + sin(tIn * PI.toFloat()) * 0.08f).coerceAtLeast(0.06f)
                }
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    switchScaleX = 1f
                    invalidate()
                }
            })
            start()
        }
    }

    /** Playful 360° celebratory spin + themed particle burst + pop chip across ALL 6 companions! */
    fun triggerSpinCelebrate() {
        val spec = COMPANION_SPECS[characterId] ?: COMPANION_SPECS.getValue("aura")
        tempMood = "happy"
        tempMoodUntilSec = loopTimeSec + 1.65f
        burstParticles(8, spec.doubleTapParticleKind)
        triggerGreetingWave(spec.doubleTapWord)
        triggerTapBounce()
        spinAnimator?.cancel()
        if (!animationActive || !isShown || windowVisibility != VISIBLE) return
        spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 560L
            interpolator = OvershootInterpolator(1.05f)
            addUpdateListener { anim ->
                spinDegCelebrate = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    spinDegCelebrate = 0f
                    invalidate()
                }
            })
            start()
        }
    }

    /** Gemmy expression-system trigger: brief mood reaction without any persistent caption bar. */
    fun triggerMood(mood: String, durationMs: Long = 1400L) {
        val spec = COMPANION_SPECS[characterId] ?: COMPANION_SPECS.getValue("aura")
        tempMood = mood.trim().lowercase()
        tempMoodUntilSec = loopTimeSec + (durationMs.coerceIn(250L, 5000L) / 1000f)
        if (tempMood == "happy" || tempMood == "wave") {
            burstParticles(if (tempMood == "happy") 7 else 5, spec.doubleTapParticleKind)
        }
        if (animationActive && isAttachedToWindow && windowVisibility == VISIBLE) {
            scheduleNextFrame()
        }
        invalidate()
    }

    fun setShowStatusJewel(show: Boolean) {
        if (showStatusJewel == show) return
        showStatusJewel = show
        invalidate()
    }

    fun setProgressPercent(percent: Int?, label: String = "") {
        val clean = percent?.coerceIn(1, 100)
        if (deepProgressPercent == clean && deepProgressLabel == label) return
        deepProgressPercent = clean
        deepProgressLabel = label
        if (clean != null) {
            if (smoothProgressPercent <= 0f) smoothProgressPercent = clean.toFloat()
            if (animationActive) scheduleNextFrame()
        } else {
            smoothProgressPercent = 0f
        }
        invalidate()
    }

    fun updateState(
        newMode: AgentMode,
        newOrbState: VoiceOrbState,
        newMicRms: Float,
        newSpeakAmplitude: Float = 0f
    ) {
        val mic = newMicRms.coerceIn(0f, 1f)
        val speaker = newSpeakAmplitude.coerceIn(0f, 1f)
        if (mode == newMode && orbState == newOrbState && targetMicRms == mic && targetSpeakAmp == speaker) return
        val changedState = mode != newMode || orbState != newOrbState
        mode = newMode
        orbState = newOrbState
        targetMicRms = mic
        targetSpeakAmp = speaker
        if (changedState) {
            if (mode == AgentMode.PAUSE) {
                stopAnimations()
                smoothAudioLevel = 0f
                smoothScale = 0.96f
                smoothSwayDeg = 0f
            } else {
                cancelFrameLoop()
                scheduleNextFrame()
            }
            invalidate()
        }
    }

    fun setDragLean(leanNormalized: Float) {
        dragLean = leanNormalized.coerceIn(-1f, 1f)
        val sign = when { dragLean > 0.35f -> 1; dragLean < -0.35f -> -1; else -> 0 }
        if (sign != 0 && sign != lastLeanSign) {
            shakeFlipCount = if (lastLeanSign != 0 && loopTimeSec - lastShakeAtSec < 0.7f) shakeFlipCount + 1 else 1
            lastLeanSign = sign
            lastShakeAtSec = loopTimeSec
            if (shakeFlipCount >= 3) {
                shakeFlipCount = 0
                tempMood = "dizzy"
                tempMoodUntilSec = loopTimeSec + 1.7f
                triggerGreetingWave("Whoa!")
            }
        }
        invalidate()
    }

    fun triggerTapBounce() {
        if (!animationActive || !isShown || windowVisibility != VISIBLE) return
        bounceAnimator?.cancel()
        bounceAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 320L
            interpolator = OvershootInterpolator(2.0f)
            addUpdateListener { anim ->
                tapBounce = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun triggerGreetingWave(label: String = "You rang?") {
        if (!animationActive || !isShown || windowVisibility != VISIBLE || mode == AgentMode.PAUSE) return
        val spec = COMPANION_SPECS[characterId] ?: COMPANION_SPECS.getValue("aura")
        greetText = label
        if (tempMood != "dizzy" && tempMood != "happy") {
            tempMood = "wave"
            tempMoodUntilSec = loopTimeSec + 1.35f
        }
        burstParticles(5, if (tempMood == "happy") spec.doubleTapParticleKind else 0)
        greetAnimator?.cancel()
        greetAnimator = ValueAnimator.ofFloat(0.01f, 1f).apply {
            duration = 1450L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                greetProgress = if (v >= 0.995f) 0f else v
                invalidate()
            }
            start()
        }
    }

    /** Sleek holographic collapse shutdown animation before quitting the service. */
    fun playQuitAnimation(onComplete: () -> Unit) {
        quitAnimator?.cancel()
        quitAnimator = ValueAnimator.ofFloat(0.01f, 1f).apply {
            duration = 320L
            interpolator = AccelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                quitProgress = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onComplete()
                }
            })
            start()
        }
    }

    fun setAnimationActive(active: Boolean) {
        animationActive = active
        if (active && isAttachedToWindow && windowVisibility == VISIBLE) {
            quitProgress = 0f
            if (!frameScheduled) scheduleNextFrame()
        } else {
            stopAnimations()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && animationActive && isAttachedToWindow) scheduleNextFrame() else cancelFrameLoop()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && animationActive && isAttachedToWindow) scheduleNextFrame() else cancelFrameLoop()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        preloadCharacter()
        if (animationActive && windowVisibility == VISIBLE) scheduleNextFrame()
    }

    override fun onDetachedFromWindow() {
        stopAnimations()
        quitAnimator?.cancel(); quitAnimator = null
        switchAnimator?.cancel(); switchAnimator = null
        spinAnimator?.cancel(); spinAnimator = null
        bounceAnimator = null
        greetAnimator = null
        decodeJob?.cancel(); decodeJob = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return
        drawBlenderCompanion3D(canvas, w, h)
    }

    private fun drawBlenderCompanion3D(canvas: Canvas, w: Float, h: Float) {
        val spec = COMPANION_SPECS[characterId] ?: COMPANION_SPECS.getValue("aura")
        val sheets = activeSheets ?: sheetCache.get(characterId)?.also { activeSheets = it } ?: return
        val paused = mode == AgentMode.PAUSE
        val speaking = !paused && orbState == VoiceOrbState.SPEAKING
        val listening = !paused && orbState == VoiceOrbState.LISTENING
        val thinking = !paused && orbState == VoiceOrbState.THINKING
        val pctActive = deepProgressPercent
        val t = loopTimeSec
        val greeting = greetProgress > 0f && !paused
        val g = greetProgress
        val q = quitProgress.coerceIn(0f, 1f)
        val activeMood = if (t < tempMoodUntilSec) tempMood else ""

        // Professionalism law: when SPEAKING, hold calmly on idle frame 0 — ZERO body pumping or frame jumps!
        // Only the live RMS equalizer mouth animates smoothly inside the glass visor.
        val sheetKey = when {
            activeMood == "happy" -> "happy"
            activeMood == "wave" || greeting -> "wave"
            thinking || pctActive != null -> "think"
            listening -> "listen"
            else -> "idle"
        }
        val pair = sheets[sheetKey] ?: sheets["idle"] ?: return
        val sheet = pair.first
        val frameCount = pair.second.coerceAtLeast(1)
        if (sheet.isRecycled) return

        val fps = when {
            speaking && activeMood != "happy" && activeMood != "wave" -> 0f // rock-steady visor lock while speaking!
            paused -> 0f
            sheetKey == "happy" || sheetKey == "wave" -> 20f
            sheetKey == "think" || sheetKey == "listen" -> 16f
            else -> 12f
        }
        val frameIdx = if (fps <= 0f) 0 else (((t * fps).toInt()) % frameCount).coerceIn(0, frameCount - 1)
        val frameW = sheet.width / frameCount
        srcRect.set(frameIdx * frameW, 0, (frameIdx + 1) * frameW, sheet.height)

        val cx = w * 0.5f + if (characterId == "nova" && !paused && !speaking) sin(t * 0.85f) * minOf(w, h) * 0.018f else 0f
        val cy = h * 0.53f
        val spriteSize = minOf(w, h) * 0.96f
        val auraR = minOf(w, h) * 0.36f
        val greetJump = if (greeting) sin(g * PI.toFloat()).coerceAtLeast(0f) * -7f * density else 0f
        val quitScale = if (q > 0f) (1f - q * 0.88f).coerceAtLeast(0.06f) else 1f
        val quitAlpha = if (q > 0f) ((1f - q) * 255f).toInt().coerceIn(0, 255) else 255
        val saveAll = if (q > 0f || paused) canvas.saveLayerAlpha(0f, 0f, w, h, if (paused) 195 else quitAlpha) else -1

        val accentA = when {
            listening -> 0xFF00F5A0.toInt()
            thinking -> 0xFFA855F7.toInt()
            else -> spec.accentA
        }
        val accentB = when {
            listening -> 0xFF00D2FF.toInt()
            thinking -> spec.accentA
            else -> spec.accentB
        }

        // 1. Sleek tapered energy waves & signature thinking halos (NO boring permanent static ring!)
        if (q == 0f && !paused) {
            if (pctActive != null) {
                val rr = auraR * 1.12f
                progressTrackPaint.strokeWidth = 2.6f * density
                canvas.drawCircle(cx, cy, rr, progressTrackPaint)
                haloArcPaint.color = spec.accentA
                haloArcPaint.strokeWidth = 3.2f * density
                tmpRect.set(cx - rr, cy - rr, cx + rr, cy + rr)
                canvas.drawArc(tmpRect, -90f, 360f * (smoothProgressPercent.coerceIn(0f, 100f) / 100f), false, haloArcPaint)
            } else if (speaking || listening || thinking) {
                val waves = if (speaking) 2 else 1
                for (i in 0 until waves) {
                    val phase = (t * (if (speaking) 1.0f else 0.72f) + i * 0.5f) % 1f
                    val wr = auraR * (0.94f + phase * 0.34f)
                    val wa = ((1f - phase) * (if (speaking) 125f + smoothAudioLevel * 75f else 95f)).toInt().coerceIn(0, 200)
                    wavePaint.color = withAlpha(if (i % 2 == 0) accentA else accentB, wa)
                    wavePaint.strokeWidth = (2.2f - phase * 1.4f).coerceAtLeast(0.75f) * density
                    canvas.drawCircle(cx, cy, wr, wavePaint)
                }
                if (thinking) {
                    val rings = if (spec.hasDualRadarThink) 2 else 1
                    for (ri in 0 until rings) {
                        val orbitR = auraR * (1.06f + ri * 0.11f)
                        canvas.save()
                        canvas.translate(cx, cy)
                        canvas.rotate(((if (ri == 0) 1f else -1.35f) * t * 155f) % 360f)
                        haloArcPaint.color = withAlpha(if (ri == 0) accentA else accentB, 215)
                        haloArcPaint.strokeWidth = 2.3f * density
                        tmpRect.set(-orbitR, -orbitR, orbitR, orbitR)
                        canvas.drawArc(tmpRect, 0f, 88f, false, haloArcPaint)
                        haloArcPaint.color = withAlpha(if (ri == 0) accentB else accentA, 170)
                        canvas.drawArc(tmpRect, 180f, 64f, false, haloArcPaint)
                        canvas.restore()
                    }
                    if (spec.hasThoughtDotsThink) {
                        for (i in 0..2) {
                            val pulse = 0.45f + 0.55f * abs(sin(t * 4.5f - i * 0.9f))
                            eqBarPaint.color = withAlpha(if (i == 2) spec.accentB else spec.accentA, (pulse * 235).toInt())
                            canvas.drawCircle(
                                cx + auraR * (0.58f + i * 0.17f),
                                cy - auraR * (0.64f + i * 0.15f),
                                (3.0f + i * 1.2f) * density,
                                eqBarPaint
                            )
                        }
                    }
                }
            }
            // Signature Pulse glowing ion thruster jet plume underneath its hover ring!
            if (spec.hasThrusterFlame) {
                val flicker = 0.72f + 0.28f * sin(t * 22f)
                eyeGlowPaint.color = withAlpha(if (thinking) spec.accentB else spec.accentA, (145 * flicker).toInt())
                tmpRect.set(cx - spriteSize * 0.085f, cy + spriteSize * 0.34f, cx + spriteSize * 0.085f, cy + spriteSize * (0.41f + 0.06f * flicker))
                canvas.drawOval(tmpRect, eyeGlowPaint)
                glintPaint.color = Color.argb((205 * flicker).toInt(), 224, 247, 255)
                tmpRect.set(cx - spriteSize * 0.036f, cy + spriteSize * 0.345f, cx + spriteSize * 0.036f, cy + spriteSize * (0.385f + 0.03f * flicker))
                canvas.drawOval(tmpRect, glintPaint)
            }
        }

        // 2. Render ray-traced Blender 3D companion with calm steady body while speaking!
        val squash = tapBounce * 0.085f
        val scaleX = smoothScale * (1f + squash) * quitScale * switchScaleX
        val scaleY = smoothScale * (1f - squash * 0.42f) * quitScale
        val greetTilt = if (greeting) sin(g * 3f * PI.toFloat()) * (1f - g) * 5.2f else 0f
        val tiltDeg = (if (speaking && activeMood != "dizzy") sin(t * 1.15f) * 1.0f else smoothSwayDeg * 0.25f) + dragLean * 12f + greetTilt + spinDegCelebrate

        // Large in-app views (Home 256dp, Live Call 276dp, >= 280px) AND speaking lock ALWAYS use crisp 512x512 HD hero stills!
        val heroKeyName = if (speaking && activeMood != "happy" && activeMood != "wave") "idle" else sheetKey
        val heroBmp = heroCache.get(heroKey(characterId, heroKeyName))?.takeIf { !it.isRecycled }
            ?: heroCache.get(heroKey(characterId, "idle"))?.takeIf { !it.isRecycled }
        val useHeroHd = heroBmp != null && ((speaking && heroKeyName == "idle") || minOf(w, h) >= 280f)
        canvas.save()
        canvas.translate(cx, cy + greetJump)
        canvas.rotate(tiltDeg)
        canvas.scale(scaleX, scaleY)
        val halfS = spriteSize * 0.5f
        drawRect.set(-halfS, -halfS, halfS, halfS)
        if (useHeroHd && heroBmp != null) {
            srcRect.set(0, 0, heroBmp.width, heroBmp.height)
            canvas.drawBitmap(heroBmp, srcRect, drawRect, bitmapPaint)
        } else {
            canvas.drawBitmap(sheet, srcRect, drawRect, bitmapPaint)
        }

        // Seamless obsidian mask + live RMS neon equalizer mouth ONLY on locked idle frame 0!
        if (speaking && !paused && q == 0f && sheetKey == "idle") {
            val mx = spriteSize * spec.mouthX
            val my = spriteSize * spec.mouthY
            maskPaint.color = spec.maskColor
            tmpRect.set(
                mx - spriteSize * spec.maskHW,
                my - spriteSize * spec.maskHH,
                mx + spriteSize * spec.maskHW,
                my + spriteSize * spec.maskHH
            )
            canvas.drawRoundRect(tmpRect, spriteSize * 0.012f, spriteSize * 0.012f, maskPaint)
            canvas.save()
            canvas.translate(mx, 0f)
            drawVoiceEqMouth(canvas, spriteSize * spec.eqScale, my + spriteSize * spec.eqYOffset, t, spec.eqColor, spec.eqBars)
            canvas.restore()
        }
        canvas.restore()

        // 3. Comedy circling stars above head when shaken dizzy!
        if (q == 0f && !paused && activeMood == "dizzy") {
            drawDizzyStarsAbove(canvas, cx, cy + greetJump - spriteSize * 0.36f, spriteSize, t)
        }

        // 4. Crisp zero-alloc sparkles, pink hearts (Nova!), and sleep Zzz particles
        for (i in 0 until pCount) {
            val life = pLife[i]
            if (life <= 0f) continue
            val k = (life / pMax[i]).coerceIn(0f, 1f)
            val px = cx + pX[i] * spriteSize
            val py = cy + greetJump + pY[i] * spriteSize
            val a = (k * 255f).toInt().coerceIn(0, 255)
            val sz = minOf(w, h) * 0.045f * (0.55f + k * 0.52f)
            when (pKind[i]) {
                0 -> {
                    sparklePath.reset()
                    sparklePath.moveTo(px, py - sz)
                    sparklePath.quadTo(px + sz * 0.16f, py - sz * 0.16f, px + sz, py)
                    sparklePath.quadTo(px + sz * 0.16f, py + sz * 0.16f, px, py + sz)
                    sparklePath.quadTo(px - sz * 0.16f, py + sz * 0.16f, px - sz, py)
                    sparklePath.quadTo(px - sz * 0.16f, py - sz * 0.16f, px, py - sz)
                    sparklePath.close()
                    particlePaint.style = Paint.Style.FILL
                    particlePaint.color = withAlpha(if (i % 2 == 0) spec.sparkleColorA else spec.sparkleColorB, a)
                    canvas.drawPath(sparklePath, particlePaint)
                }
                1 -> {
                    val zs = minOf(w, h) * (0.032f + (1f - k) * 0.022f)
                    zPath.reset()
                    zPath.moveTo(px - zs * 0.55f, py - zs * 0.55f)
                    zPath.lineTo(px + zs * 0.55f, py - zs * 0.55f)
                    zPath.lineTo(px - zs * 0.55f, py + zs * 0.55f)
                    zPath.lineTo(px + zs * 0.55f, py + zs * 0.55f)
                    particlePaint.style = Paint.Style.STROKE
                    particlePaint.strokeWidth = 2.0f * density
                    particlePaint.strokeCap = Paint.Cap.ROUND
                    particlePaint.strokeJoin = Paint.Join.ROUND
                    particlePaint.color = withAlpha(0xFF93C5FD.toInt(), a)
                    canvas.drawPath(zPath, particlePaint)
                }
                2 -> {
                    heartPath.reset()
                    heartPath.moveTo(px, py + sz * 0.72f)
                    heartPath.cubicTo(px - sz * 1.1f, py + sz * 0.05f, px - sz * 0.85f, py - sz * 0.85f, px, py - sz * 0.25f)
                    heartPath.cubicTo(px + sz * 0.85f, py - sz * 0.85f, px + sz * 1.1f, py + sz * 0.05f, px, py + sz * 0.72f)
                    heartPath.close()
                    particlePaint.style = Paint.Style.FILL
                    particlePaint.color = withAlpha(0xFFFF6BA8.toInt(), a)
                    canvas.drawPath(heartPath, particlePaint)
                }
            }
        }

        // 5. Whisper-brief auto-hiding expression pop-chip (zero persistent top caption bar!)
        if (greeting && g < 0.88f && q == 0f && greetText.isNotBlank()) {
            val popAlpha = when {
                g < 0.16f -> g / 0.16f
                g > 0.70f -> (0.88f - g) / 0.18f
                else -> 1f
            }.coerceIn(0f, 1f)
            val textSz = (minOf(w, h) * 0.095f).coerceIn(10f * density, 15f * density)
            chipTextPaint.textSize = textSz
            chipTextPaint.color = withAlpha(0xFFE0F7FF.toInt(), (popAlpha * 255).toInt())
            val padX = textSz * 0.82f
            val tw = chipTextPaint.measureText(greetText)
            val bh = textSz * 1.65f
            val bx = cx.coerceIn(tw * 0.5f + padX + 4f, (w - tw * 0.5f - padX - 4f).coerceAtLeast(tw * 0.5f + padX + 4f))
            val by = (cy - spriteSize * 0.44f - g * 4f * density).coerceAtLeast(bh * 0.55f + 2f)
            val br = bh * 0.5f
            tmpRect.set(bx - tw * 0.5f - padX, by - br, bx + tw * 0.5f + padX, by + br)
            chipBgPaint.color = Color.argb((popAlpha * 230).toInt(), 11, 18, 36)
            canvas.drawRoundRect(tmpRect, br, br, chipBgPaint)
            visorStrokePaint.color = withAlpha(accentA, (popAlpha * 185).toInt())
            visorStrokePaint.strokeWidth = 1.2f * density
            canvas.drawRoundRect(tmpRect, br, br, visorStrokePaint)
            chipTextPaint.getFontMetrics(chipMetrics)
            canvas.drawText(greetText, bx, by - (chipMetrics.ascent + chipMetrics.descent) * 0.5f, chipTextPaint)
            chipTextPaint.color = Color.WHITE
        }

        if (showStatusJewel && q == 0f) {
            val jewelR = 4.2f * density
            val jx = cx + auraR * 0.82f
            val jy = cy + auraR * 0.82f
            jewelPaint.color = if (ai.skydive.agent.service.McpState.brainLive.value) 0xFF34D399.toInt() else 0xFFEF4444.toInt()
            canvas.drawCircle(jx, jy, jewelR, jewelPaint)
            canvas.drawCircle(jx, jy, jewelR, jewelStrokePaint)
        }

        if (saveAll >= 0) canvas.restoreToCount(saveAll)
    }

    private fun drawVoiceEqMouth(canvas: Canvas, botSize: Float, mouthY: Float, t: Float, accentColor: Int, bars: Int = 5) {
        val barW = botSize * (if (bars > 5) 0.0068f else 0.0096f)
        val gap = botSize * (if (bars > 5) 0.029f else 0.038f)
        val halfSpan = bars / 2
        eqBarPaint.color = accentColor
        val voiceEnergy = (0.38f + smoothAudioLevel * 1.05f).coerceIn(0.32f, 1.48f)
        for (i in -halfSpan..halfSpan) {
            val centerWeight = 1.0f - abs(i) * (if (bars > 5) 0.11f else 0.16f)
            val wave = 0.24f + 0.76f * abs(sin(t * 15.5f + i * 1.35f))
            val bh = botSize * (0.0072f + 0.025f * wave * voiceEnergy * centerWeight)
            val bx = i * gap
            tmpRect.set(bx - barW, mouthY - bh, bx + barW, mouthY + bh)
            canvas.drawRoundRect(tmpRect, barW, barW, eqBarPaint)
        }
    }

    private fun drawDizzyStarsAbove(canvas: Canvas, cx: Float, cy: Float, refSize: Float, t: Float) {
        val rx = refSize * 0.22f
        val ry = refSize * 0.055f
        for (i in 0..2) {
            val a = t * 5.2f + i * 2.094f
            val sx = cx + cos(a) * rx
            val sy = cy + sin(a) * ry
            val sz = refSize * 0.046f
            sparklePath.reset()
            sparklePath.moveTo(sx, sy - sz)
            sparklePath.quadTo(sx + sz * 0.2f, sy - sz * 0.2f, sx + sz, sy)
            sparklePath.quadTo(sx + sz * 0.2f, sy + sz * 0.2f, sx, sy + sz)
            sparklePath.quadTo(sx - sz * 0.2f, sy + sz * 0.2f, sx - sz, sy)
            sparklePath.quadTo(sx - sz * 0.2f, sy - sz * 0.2f, sx, sy - sz)
            sparklePath.close()
            particlePaint.style = Paint.Style.FILL
            particlePaint.color = 0xFFFFD84D.toInt()
            canvas.drawPath(sparklePath, particlePaint)
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
