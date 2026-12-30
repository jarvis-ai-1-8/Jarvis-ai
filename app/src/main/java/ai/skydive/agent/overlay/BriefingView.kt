package ai.skydive.agent.overlay

import ai.skydive.agent.brain.VisualBrief
import ai.skydive.agent.brain.VisualKnowledge
import ai.skydive.agent.service.McpState
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.webkit.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import java.io.ByteArrayInputStream

/** Only the packaged renderer runs scripts. Public results cross as data, never HTML instructions. */
@SuppressLint("SetJavaScriptEnabled")
internal class BriefingView(context: Context) : WebView(context) {
    private val codec = Json { encodeDefaults = true }
    private val origin = "https://brief.deepdive.invalid/"
    private var presented: VisualBrief? = null
    private var lightText = false
    private var ready = false
    var resize: ((Int)->Unit)? = null
    var move: ((Int,Int)->Unit)? = null
    private var dragging = false
    private var previousX = 0f
    private var previousY = 0f

    init {
        setBackgroundColor(Color.TRANSPARENT)
        overScrollMode = OVER_SCROLL_NEVER
        isHorizontalScrollBarEnabled = false
        settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
        }
        webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String?) {
                val height = title?.takeIf { it.startsWith("height:") }?.substringAfter(':')?.toIntOrNull() ?: return
                resize?.invoke((height.coerceIn(80,3000)*resources.displayMetrics.density).toInt()+2)
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val path = request.url.toString()
                val name = path.removePrefix(origin)
                if (path.startsWith(origin) && name in listOf("briefing.html","space.woff2","manrope.woff2","tomorrow.woff2")) {
                    val html = name.endsWith(".html")
                    return WebResourceResponse(if(html) "text/html" else "font/woff2",if(html) "UTF-8" else null,context.assets.open(name))
                }
                if (!request.isForMainFrame && (path.startsWith("data:image/") || VisualKnowledge.imageUrl(path).isNotBlank())) return null
                return WebResourceResponse("text/plain","UTF-8",ByteArrayInputStream(byteArrayOf()))
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (!request.isForMainFrame) return uri.toString() != "about:srcdoc"
                if (uri.toString() == "deepdive://close") {
                    presented?.let {
                        if (McpState.replaceBrief(it.id,null) && VisualKnowledge.busy) VisualKnowledge.stopBackground()
                    }
                } else if (request.hasGesture() && uri.scheme=="https" && !uri.host.isNullOrEmpty() && uri.userInfo==null) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                return true
            }
            override fun onPageFinished(view: WebView, url: String?) {
                if (url == origin+"briefing.html") { ready = true; deliver() }
            }
        }
        loadUrl(origin+"briefing.html")
    }

    fun show(model: VisualBrief, dark: Boolean) {
        if (model==presented && lightText==dark) return
        presented=model
        lightText=dark
        deliver()
    }

    private fun deliver() {
        val model=presented ?: return
        if (!ready) return
        val data=Base64.encodeToString(codec.encodeToString(model).toByteArray(),Base64.NO_WRAP)
        val still=!ValueAnimator.areAnimatorsEnabled()
        evaluateJavascript("window.showBrief(JSON.parse(new TextDecoder().decode(Uint8Array.from(atob('$data'),c=>c.charCodeAt(0)))),$lightText,$still)",null)
    }

    private var voiceJob: Job? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        voiceJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            McpState.speakAmplitude.collect { level ->
                if (ready && presented != null && level.isFinite()) {
                    evaluateJavascript("window.voiceLevel?.($level)", null)
                    delay(65)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        voiceJob?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val density=resources.displayMetrics.density
        if (event.actionMasked==MotionEvent.ACTION_DOWN) {
            dragging=move!=null && event.x < 54*density && event.y < 46*density && scrollY==0
            previousX=event.rawX
            previousY=event.rawY
        }
        if (!dragging) return super.onTouchEvent(event)
        if (event.actionMasked==MotionEvent.ACTION_MOVE) {
            move?.invoke((event.rawX-previousX).toInt(),(event.rawY-previousY).toInt())
            previousX=event.rawX
            previousY=event.rawY
        }
        if (event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL) dragging=false
        return true
    }

    fun dispose() {
        voiceJob?.cancel()
        resize=null
        move=null
        presented=null
        ready=false
        runCatching { evaluateJavascript("window.stopBriefTimers?.()", null) }
        stopLoading()
        destroy()
    }
}

@Composable
internal fun BriefingPanel(model: VisualBrief, dark: Boolean, modifier: Modifier) {
    AndroidView(factory={ BriefingView(it) }, modifier=modifier, onRelease={ it.dispose() },
        update={ it.show(model,dark) })
}

/** A bounded, non-modal window keeps the rest of the screen available to the foreground app. */
internal class FloatingBrief(private val context: Context, private val wm: WindowManager) {
    private val dm get() = context.resources.displayMetrics
    private fun px(dp: Int) = (dm.density*dp).toInt()
    private val params=WindowManager.LayoutParams(
        minOf(dm.widthPixels,px(430)),px(180),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity=Gravity.TOP or Gravity.START
        y=px(72)
    }
    private val panel=BriefingView(context)
    init {
        panel.resize={ h -> params.height=h; fit() }
        panel.move={ x,y -> params.x+=x;params.y+=y;fit() }
        try {
            wm.addView(panel,params)
        } catch (t: Throwable) {
            panel.dispose()
            throw t
        }
    }
    fun fit() {
        params.width=minOf(dm.widthPixels,px(430))
        params.height=minOf(params.height,(dm.heightPixels*.72f).toInt())
        params.x=params.x.coerceIn(0,maxOf(0,dm.widthPixels-params.width))
        params.y=params.y.coerceIn(0,maxOf(0,dm.heightPixels-params.height-px(52)))
        if (panel.isAttachedToWindow) runCatching { wm.updateViewLayout(panel,params) }
    }
    fun show(value: VisualBrief) = panel.show(value,true)
    fun close() {
        runCatching { wm.removeViewImmediate(panel) }
        panel.dispose()
    }
}
