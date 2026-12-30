package ai.skydive.agent.overlay

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.control.ExecutionControlGate
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.OverlayHighlight
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** A user mark is a read-only point, never authorization to tap the app underneath. */
internal object ScreenMarker {
    private const val KEEP_MS = 30_000L
    private val questions = Regex(
        """(?:what (?:am i|did i|have i|is|s) (?:just )?(?:highlighting|highlighted|highlight|marking|marked|mark|pointing (?:at|to)|selected|selecting)|(?:what is|what s|read|describe|identify|tell me about) (?:the |my )?(?:highlighted|marked|selected) (?:item|text|area|button|part|option)|(?:अभी |abhi )?(?:मैं |मैंने |maine |main |mai )?(?:क्या |kya )(?:हाइलाइट|हाईलाइट|हाई लाइट|मार्क|highlight|mark) (?:कर रहा हूँ|कर रहा हूं|कर रही हूँ|कर रही हूं|किया है|किया|kiya hai|kiya|kar raha hu|kar raha hoon|kar rahi hu|kar rahi hoon|कर रहा हूं अभी))"""
    )

    fun question(text: String): Boolean {
        val s = text.lowercase().replace(Regex("""[’'.,!?।\s]+"""), " ").trim()
            .removePrefix("please ").removeSuffix(" right now").removeSuffix(" now")
        return questions.matches(s)
    }

    private data class Mark(val pkg: String, val epoch: Long, val x: Float, val y: Float,
                            val fingerprint: ByteArray, val outline: OverlayHighlight, val at: Long)
    private val mark = AtomicReference<Mark?>(null)
    private var picker: View? = null
    private var timer: Job? = null
    private var selection: Job? = null

    internal fun pick(tree: UiTreeSnapshot, x: Float, y: Float): UiNodeSnapshot? {
        if (x !in 0f..<tree.screenWidth.toFloat() || y !in 0f..<tree.screenHeight.toFloat()) return null
        val hits = tree.nodes.filter { x >= it.leftPx && x < it.rightPx && y >= it.topPx && y < it.bottomPx }
        if (hits.any { it.password || it.editable }) return null
        val named = hits.filter { !it.scrollable && it.label.isNotBlank() }
        // A label nested inside a button wins. Unrelated overlapping controls are ambiguous.
        return named.filter { child ->
            named.all { it.leftPx <= child.leftPx && it.topPx <= child.topPx &&
                it.rightPx >= child.rightPx && it.bottomPx >= child.bottomPx }
        }.distinctBy { it.label.trim() }.singleOrNull()
    }

    private fun fingerprint(node: UiNodeSnapshot) = MessageDigest.getInstance("SHA-256")
        .digest(listOf(node.label, node.className, node.viewIdResourceName, node.leftPx, node.topPx,
            node.rightPx, node.bottomPx, node.clickable, node.selected, node.checked)
            .joinToString("\u0000").toByteArray(Charsets.UTF_8))

    private fun available(svc: Screen, pkg: String, epoch: Long) =
        svc === Screen.instance && pkg.isNotBlank() && pkg != svc.packageName &&
            !JarvisPolicy.asleep(svc) && McpState.mode.value != AgentMode.PAUSE &&
            !ExecutionControlGate.isUserPaused() && AutomationSettings.isEnabled(svc, AutomationFeature.SCREEN_CONTROL) &&
            svc.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            svc.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false &&
            !JarvisPolicy.protected(svc, pkg) && Screen.currentEpoch() == epoch && Screen.foregroundPackage() == pkg

    private fun read(pkg: String, epoch: Long, x: Float, y: Float): UiNodeSnapshot? {
        val svc = Screen.instance ?: return null
        return runCatching {
            if (!available(svc, pkg, epoch)) return null
            val tree = svc.captureUiTree(220, updateActionCache = false)
            if (tree.foregroundPackage != pkg || tree.epochId != epoch || !available(svc, pkg, epoch)) return null
            pick(tree, x, y)
        }.getOrNull()
    }

    fun tapHere(pkg:String, active:()->Boolean):String {
        val saved = mark.get()
        if (saved != null && McpState.highlight.value === saved.outline) return tap(pkg,active)
        return Screen.instance?.tapVisibleCursor(pkg,active) ?: "Screen Control is offline."
    }

    fun tap(pkg:String,active:()->Boolean):String {
        val item = mark.get() ?: return "Choose Mark and point at the spot first."
        val svc = Screen.instance ?: return "Screen Control is offline."
        if (item.pkg != pkg || !active() || !available(svc,pkg,item.epoch) ||
            SystemClock.elapsedRealtime()-item.at !in 0L..KEEP_MS || McpState.highlight.value !== item.outline ||
            !mark.compareAndSet(item,null)) return "Mark the spot again."
        McpState.setHighlight(null)
        return if (svc.pressMarkedSpot(pkg,item.epoch,item.x,item.y) {
                active() && available(svc,pkg,item.epoch) && fingerprint(it).contentEquals(item.fingerprint)
            }) "Tapped the marked point." else "Mark the spot again."
    }

    fun answer(): String {
        val current = mark.get() ?: return "Tap the floating assistant, choose Mark and point to the item."
        val node = if (SystemClock.elapsedRealtime() - current.at in 0L..KEEP_MS &&
            McpState.highlight.value === current.outline) read(current.pkg,current.epoch,current.x,current.y) else null
        if (node == null || !fingerprint(node).contentEquals(current.fingerprint) || mark.get() !== current) {
            if (mark.compareAndSet(current,null) && McpState.highlight.value === current.outline) McpState.setHighlight(null)
            return "That mark changed or expired. Mark the item again."
        }
        return "You highlighted “" + node.label.trim().take(140) + "”."
    }

    private fun removePicker() {
        val view = picker ?: return
        picker = null
        runCatching { view.context.getSystemService(WindowManager::class.java).removeViewImmediate(view) }
    }

    fun clear() {
        selection?.cancel()
        timer?.cancel()
        selection = null
        timer = null
        removePicker()
        val old = mark.getAndSet(null)
        if (old != null && McpState.highlight.value === old.outline) McpState.setHighlight(null)
    }

    fun start(context: Context, scope: CoroutineScope, notify: (String) -> Unit) {
        clear()
        val svc = Screen.instance ?: return notify("Enable Android Screen Control first.")
        val pkg = Screen.foregroundPackage()
        val epoch = Screen.currentEpoch()
        if (!available(svc,pkg,epoch)) return notify("Mark is unavailable on this screen.")
        val view = ArrowPicker(context) { x,y ->
            removePicker()
            if (x == null) {
                clear()
            } else {
                selection = scope.launch {
                    val node = withContext(Dispatchers.IO) { read(pkg,epoch,x,y) }
                    if (!isActive) return@launch
                    if (node == null || !available(svc,pkg,epoch)) {
                        timer?.cancel()
                        timer = null
                        selection = null
                        notify("No readable label here. Try marking the text.")
                        return@launch
                    }
                    val outline = OverlayHighlight(node.leftPx.toFloat(),node.topPx.toFloat(),
                        node.rightPx.toFloat(),node.bottomPx.toFloat(),"Marked",x,y,
                        kind = "teach", autoExpireMs = KEEP_MS)
                    mark.set(Mark(pkg,epoch,x,y,fingerprint(node),outline,SystemClock.elapsedRealtime()))
                    McpState.setHighlight(outline)
                    McpState.notifyCursorPoint(x,y,press=false,travelMs=65L)
                    notify("Marked · Say “click here” or ask what it is")
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        if (runCatching { context.getSystemService(WindowManager::class.java).addView(view,params) }.isFailure)
            return notify("Couldn't show the marker.")
        picker = view
        val start = SystemClock.elapsedRealtime()
        timer = scope.launch {
            while (isActive) {
                delay(350)
                val now = SystemClock.elapsedRealtime()
                val item = mark.get()
                if ((item == null && now - start > 10_000L) ||
                    (item != null && (now - item.at > KEEP_MS || McpState.highlight.value !== item.outline)) ||
                    !withContext(Dispatchers.IO) { available(svc,pkg,epoch) }) {
                    clear()
                    break
                }
            }
        }
    }

    /** Consumes one gesture, then removes the touchable window before inspecting the app. */
    @SuppressLint("ClickableViewAccessibility")
    private class ArrowPicker(context: Context, val done: (Float?, Float) -> Unit) : View(context) {
        private val d = resources.displayMetrics.density
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private var xTip = 0f
        private var yTip = 0f
        private var dragging = false
        private val cancelBottom get() = 92f*d
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    dragging = true
                    xTip = e.x
                    yTip = e.y
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    if (e.y < cancelBottom && e.y >= 40*d && e.x > width - 94*d) done(null,0f)
                    else done(e.rawX,e.rawY)
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> done(null,0f)
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(0x1A00111D)
            pen.style = Paint.Style.FILL
            pen.color = 0xEE101D2A.toInt()
            canvas.drawRoundRect(12*d,40*d,width-12*d,cancelBottom,18*d,18*d,pen)
            pen.textSize = 13*d
            pen.color = 0xFFFFFFFF.toInt()
            canvas.drawText("Point and release to mark",24*d,71*d,pen)
            pen.color = 0xFF78E7FF.toInt()
            canvas.drawText("Cancel",width-76*d,71*d,pen)
            if (!dragging) return
            val dx = if (xTip < width / 2) 1f else -1f
            val dy = if (yTip < height / 2) 1f else -1f
            pen.style = Paint.Style.STROKE
            for (i in 0..1) {
                pen.strokeWidth = (if (i==0) 6 else 3)*d
                pen.color = if (i==0) 0xCC0B1821.toInt() else 0xFF70EEFF.toInt()
                canvas.drawCircle(xTip,yTip,17*d,pen)
                val a = xTip + dx*15*d
                val b = yTip + dy*15*d
                canvas.drawLine(a,b,a+dx*43*d,b+dy*43*d,pen)
                canvas.drawLine(a,b,a+dx*16*d,b,pen)
                canvas.drawLine(a,b,a,b+dy*16*d,pen)
            }
        }
    }
}
