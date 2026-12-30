package ai.skydive.agent.vision

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.capabilities.CrossScriptMatcher
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.service.McpState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class IndexedScreenButton(
    val nodeId: String,
    val label: String,
    val skeleton: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val epochId: Long = 0L,
    val viewIdResourceName: String = ""
)

data class LiveScreenSnapshot(
    val timestampMs: Long,
    val packageName: String,
    val appName: String,
    val isHomeScreenWallpaper: Boolean,
    val screenKind: String,
    val headerLabels: List<String>,
    val contentSnippets: List<String>,
    val buttons: List<IndexedScreenButton>,
    val jpegBytes: ByteArray?,
    val compactTree: String = ""
) {
    fun toInstantSpokenSummary(hindi: Boolean = false): String {
        if (isHomeScreenWallpaper) {
            val icons = contentSnippets.take(4).joinToString(", ")
            return if (hindi) {
                if (icons.isNotBlank()) "अभी आप अपनी होम स्क्रीन पर हैं — आपका वॉलपेपर और $icons जैसे ऐप्स दिख रहे हैं।"
                else "अभी आप अपनी फ़ोन की होम स्क्रीन पर हैं, जहाँ आपका वॉलपेपर दिख रहा है।"
            } else {
                if (icons.isNotBlank()) "You are on your home screen right now — I can see your wallpaper along with $icons."
                else "You are on your phone's home screen right now — your wallpaper is visible."
            }
        }
        val highlights = (headerLabels.take(2) + contentSnippets.take(4)).distinct().take(5)
            .ifEmpty { buttons.map { it.label }.filter { it.isNotBlank() }.distinct().take(4) }
        return if (hindi) {
            if (highlights.isNotEmpty()) "आप अभी $appName के अंदर हैं — स्क्रीन पर ${highlights.joinToString(", ")} दिख रहा है।"
            else "आप अभी $appName की स्क्रीन पर हैं।"
        } else {
            if (highlights.isNotEmpty()) "You're inside $appName right now — on screen I see ${highlights.joinToString(", ")}."
            else "You're currently looking at $appName."
        }
    }

    fun toPromptContextBlock(): String {
        val sceneDesc = if (isHomeScreenWallpaper) {
            "Android Home Screen (User's Wallpaper & Launcher Icons visible)"
        } else {
            "$appName ($packageName) — $screenKind"
        }
        val rawBody = buildString {
            appendLine("ACTIVE_SCREEN: $sceneDesc")
            if (headerLabels.isNotEmpty()) appendLine("HEADERS: ${headerLabels.take(5).joinToString(" | ")}")
            if (contentSnippets.isNotEmpty()) appendLine("VISIBLE_CONTENT: ${contentSnippets.take(12).joinToString(" | ")}")
            val btnNames = buttons.map { it.label }.filter { it.isNotBlank() }.distinct().take(12)
            if (btnNames.isNotEmpty()) appendLine("CLICKABLE_CONTROLS: ${btnNames.joinToString(", ")}")
            if (compactTree.isNotBlank()) {
                appendLine("COMPACT_UI_TREE:")
                appendLine(compactTree.trim().take(2400))
            }
        }
        return SafetyFloorAndTaintGuard.sanitizeAndWrapUntrustedScreenText(rawBody, packageName.ifBlank { "home" })
    }
}

object LiveScreenMemoryEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastJpegAtElapsedMs = AtomicLong(0L)
    private const val JPEG_MIN_INTERVAL_MS = 500L

    @Volatile private var debounceJob: Job? = null
    @Volatile private var cachedLauncherPkgs: Set<String> = emptySet()
    @Volatile private var launcherCacheAtMs: Long = 0L
    @Volatile var latestSnapshot: LiveScreenSnapshot? = null
        private set

    @Volatile private var dirty = false
    @Volatile private var eventReadInProgress = false
    private var frameRequested = false
    private var pendingPackage = ""
    @Volatile private var screenGeneration = 0L

    private fun readingEnabled(context: Context): Boolean =
        !ai.skydive.agent.core.JarvisPolicy.sleeping &&
            McpState.mode.value != ai.skydive.agent.core.AgentMode.PAUSE &&
            ai.skydive.agent.core.AutomationSettings.isEnabled(context, ai.skydive.agent.core.AutomationFeature.SCREEN_CONTROL)

    @Volatile private var lastScreenDigestHash: String = ""
    @Volatile private var onScreenChanged: ((LiveScreenSnapshot, String) -> Unit)? = null

    fun setOnLiveScreenChangedListener(listener: ((LiveScreenSnapshot, String) -> Unit)?) {
        onScreenChanged = listener
        if (listener == null) lastScreenDigestHash = ""
    }

    fun computeDigestHash(snap: LiveScreenSnapshot): String {
        val payload = buildString(512) {
            append(snap.packageName).append('|').append(snap.screenKind).append('|')
            snap.headerLabels.forEach { append(it).append(';') }
            append('|')
            snap.contentSnippets.forEach { append(it).append(';') }
            append('|')
            append(snap.compactTree)
        }
        return java.security.MessageDigest.getInstance("SHA-1")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
    }

    @Synchronized fun clearForSleep() {
        screenGeneration++
        dirty = false
        frameRequested = false
        pendingPackage = ""
        lastScreenDigestHash = ""
        eventReadInProgress = false
        debounceJob?.cancel()
        debounceJob = null
        latestSnapshot = null
    }

    // One reader per burst. A change during capture must trigger one more read.
    @Synchronized fun onWindowOrContentChanged(context: Context, packageName: String, captureVisualFrame: Boolean = true) {
        val app = context.applicationContext
        // Do not let our own overlay animation invalidate a live snapshot of the app behind it.
        if (packageName == app.packageName && !McpState.appInForeground.value) return
        if (!readingEnabled(app) || packageName.isBlank() ||
            packageName == app.packageName || ai.skydive.agent.core.JarvisPolicy.protected(app, packageName)) {
            clearForSleep()
            return
        }
        if (pendingPackage != packageName) {
            screenGeneration++
            pendingPackage = packageName
            latestSnapshot = null
            lastScreenDigestHash = ""
            frameRequested = false
        }
        dirty = true
        frameRequested = frameRequested || captureVisualFrame
        if (debounceJob != null) return
        debounceJob = scope.launch {
            val owner = coroutineContext[kotlinx.coroutines.Job]
            try {
                while (true) {
                    // Coalesce fast scroll events. The live call has a separate JPEG producer.
                    delay(if (onScreenChanged != null) 16L else 32L)
                    val frame = synchronized(this@LiveScreenMemoryEngine) {
                        if (owner !== debounceJob || !dirty) {
                            if (owner === debounceJob) debounceJob = null
                            return@launch
                        }
                        eventReadInProgress = true
                        dirty = false
                        frameRequested.also { frameRequested = false }
                    }
                    try {
                        runCatching { refreshNow(app, includeJpeg = frame && shouldCaptureBackgroundJpeg()) }
                    } finally {
                        synchronized(this@LiveScreenMemoryEngine) {
                            if (owner === debounceJob) eventReadInProgress = false
                        }
                    }
                }
            } finally {
                synchronized(this@LiveScreenMemoryEngine) { if (owner === debounceJob) debounceJob = null }
            }
        }
    }

    private fun shouldCaptureBackgroundJpeg(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (McpState.appInForeground.value || onScreenChanged != null) return false
        if (!McpState.isInLiveCall.value && !ai.skydive.agent.voice.JarvisSessionManager.isSessionActive()) return false
        return (SystemClock.elapsedRealtime() - lastJpegAtElapsedMs.get()) >= JPEG_MIN_INTERVAL_MS
    }

    fun refreshNow(context: Context, includeJpeg: Boolean = false): LiveScreenSnapshot? {
        val version = screenGeneration
        val capturedAt = System.currentTimeMillis()
        if (context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) return null
        if (!readingEnabled(context)) return null
        val svc = SkydiveAccessibilityService.instance ?: return null
        // Keep background reads isolated from the action engine's #P node cache so live taps never race.
        val tree = runCatching { svc.captureUiTree(maxNodes = 220, updateActionCache = false) }.getOrNull() ?: return null
        val pkg = tree.foregroundPackage.ifBlank { SkydiveAccessibilityService.foregroundPackage() }
        if (pkg.isBlank() || pkg == context.packageName || ai.skydive.agent.core.JarvisPolicy.protected(context,pkg)) return null
        if (tree.nodes.any { it.password && it.focused }) return null
        val isHome = isLauncherPackage(context, pkg)
        val appLabel = if (isHome) "Home Screen" else resolveFriendlyAppName(context, pkg)
        val screenH = tree.screenHeight.coerceAtLeast(1)

        val headers = ArrayList<String>(6)
        val content = ArrayList<String>(16)
        val buttons = ArrayList<IndexedScreenButton>(36)

        for (n: UiNodeSnapshot in tree.nodes) {
            if (n.password) continue
            val lbl = n.label.trim()
            if (lbl.isNotEmpty()) {
                if (n.topPx < (screenH * 0.14f)) {
                    if (lbl !in headers && headers.size < 6) headers.add(lbl.take(64))
                } else {
                    if (lbl !in content && content.size < 18) content.add(lbl.take(110))
                }
            }
            if (n.clickable || n.editable) {
                val resShort = n.viewIdResourceName.substringAfterLast('/', "").trim()
                val keyLabel = lbl.ifBlank { n.hint.trim() }.ifBlank { resShort }.take(64)
                if (keyLabel.isNotEmpty() || n.editable) {
                    buttons.add(
                        IndexedScreenButton(
                            nodeId = n.id,
                            label = keyLabel,
                            skeleton = CrossScriptMatcher.toConsonantSkeleton(keyLabel),
                            bounds = Rect(n.leftPx, n.topPx, n.rightPx, n.bottomPx),
                            clickable = n.clickable,
                            editable = n.editable,
                            epochId = tree.epochId,
                            viewIdResourceName = n.viewIdResourceName
                        )
                    )
                }
            }
        }

        val screenKind = classifyScreenKind(pkg, isHome, headers, content, buttons)
        var jpeg: ByteArray? = null
        if (includeJpeg && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !McpState.appInForeground.value) {
            val nowEl = SystemClock.elapsedRealtime()
            val previous = lastJpegAtElapsedMs.get()
            if (nowEl - previous >= JPEG_MIN_INTERVAL_MS && lastJpegAtElapsedMs.compareAndSet(previous, nowEl)) {
                val shot = runCatching { svc.captureScreenJpeg(maxWidth = 1080, quality = 84, reuseIfFreshMs = 0L)?.first }.getOrNull()
                if (shot != null && shot.isFile && shot.length() > 256L) {
                    jpeg = runCatching { shot.readBytes() }.getOrNull()
                }
            }
        }

        val compactTree = SkydiveAccessibilityService.buildCompactTreeString(tree)
        val snap = LiveScreenSnapshot(
            timestampMs = capturedAt,
            packageName = pkg,
            appName = appLabel,
            isHomeScreenWallpaper = isHome,
            screenKind = screenKind,
            headerLabels = headers,
            contentSnippets = content,
            buttons = buttons,
            jpegBytes = jpeg,
            compactTree = compactTree
        )
        if (version != screenGeneration || SkydiveAccessibilityService.foregroundPackage() != pkg) return null
        val hash = computeDigestHash(snap)
        val listenerToNotify: ((LiveScreenSnapshot, String) -> Unit)?
        synchronized(this) {
            if (version != screenGeneration || !readingEnabled(context)) return null
            if ((latestSnapshot?.timestampMs ?: 0L) > capturedAt) return latestSnapshot?.takeIf { it.packageName == pkg }
            latestSnapshot = snap
            listenerToNotify = if (hash != lastScreenDigestHash || jpeg != null) {
                lastScreenDigestHash = hash
                onScreenChanged
            } else null
        }
        listenerToNotify?.invoke(snap, hash)
        return snap
    }

    fun getFreshSnapshot(context: Context, maxAgeMs: Long = 120L, ensureJpeg: Boolean = false): LiveScreenSnapshot? {
        if (!readingEnabled(context) ||
            context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) return null
        val active = SkydiveAccessibilityService.foregroundPackage()
        if (ai.skydive.agent.core.JarvisPolicy.protected(context, active)) return null
        val cur = latestSnapshot
        val fresh = !dirty && !eventReadInProgress && cur != null && cur.packageName == active && (System.currentTimeMillis() - cur.timestampMs) in 0L..maxAgeMs && (!ensureJpeg || cur.jpegBytes != null)
        return if (fresh) cur else refreshNow(context, includeJpeg = ensureJpeg)
    }

    fun findInstantButton(query: String): IndexedScreenButton? {
        val snap = latestSnapshot ?: return null
        if (System.currentTimeMillis() - snap.timestampMs > 2_000L) return null
        val qNorm = normalizeButtonQuery(query)
        if (qNorm.isEmpty()) return null
        val synonyms = BUTTON_SYNONYMS[qNorm] ?: listOf(qNorm)
        var best: IndexedScreenButton? = null
        var bestScore = 0f
        var tied = false
        for (btn in snap.buttons) {
            if (btn.label.isBlank()) continue
            val lblLow = btn.label.lowercase(Locale.US).trim()
            for (syn in synonyms) {
                val s = when {
                    lblLow == syn -> if (lblLow == qNorm) 1.0f else 0.98f
                    qNorm == "send" -> 0f
                    lblLow.startsWith("$syn ") || lblLow.endsWith(" $syn") -> 0.93f
                    lblLow.contains(syn) -> 0.86f
                    else -> CrossScriptMatcher.scoreCrossScriptMatch(syn, btn.label)
                }
                if (s > bestScore) {
                    bestScore = s
                    best = btn
                    tied = false
                } else if (s == bestScore && best != btn) tied = true
            }
        }
        return if (!tied && bestScore >= 0.80f) best else null
    }

    internal fun normalizeButtonQuery(raw: String): String {
        var s = raw.trim().lowercase(Locale.US)
            .replace(Regex("^(?:(?:the|this|that|my|on|to)\\s+)+"), "")
            .replace(Regex("(?:\\s+(?:button|btn|btton|icon|tab|option|menu|bar|page|screen))+$"), "")
            .replace("okay", "ok")
            .replace("o k", "ok")
            .replace("btton", "")
            .trim()
        if (s in setOf("reels", "messages", "comments")) {
            s = s.dropLast(1)
        }
        return s
    }

    private val BUTTON_SYNONYMS: Map<String, List<String>> = mapOf(
        "ok" to listOf("ok", "okay", "got it", "confirm", "accept", "yes", "ठीक है", "ओके"),
        "reel" to listOf("reel", "reels", "clips", "clips_tab", "reels_tab", "shorts", "रील", "रील्स"),
        "search" to listOf("search", "explore", "find", "search_tab", "खोजें"),
        "home" to listOf("home", "feed", "feed_tab", "होम"),
        "profile" to listOf("profile", "account", "profile_tab", "you"),
        "message" to listOf("message", "messages", "direct", "inbox", "dm", "chat", "messenger"),
        "like" to listOf("like", "heart", "love"),
        "comment" to listOf("comment", "comments", "reply"),
        "share" to listOf("share", "forward"),
        "allow" to listOf("allow", "while using the app", "only this time", "grant", "अनुमति दें"),
        "cancel" to listOf("cancel", "dismiss", "no thanks", "not now", "रद्द करें"),
        "send" to listOf("send", "send message", "भेजें", "पठाउनुहोस्"),
        "next" to listOf("next", "continue", "proceed", "आगे"),
        "done" to listOf("done", "finish", "save", "complete", "हो गया"),
        "skip" to listOf("skip", "skip ad", "skip ads", "स्किप")
    )

    internal fun classifyScreenKind(
        pkg: String,
        isHome: Boolean,
        headers: List<String>,
        content: List<String>,
        buttons: List<IndexedScreenButton>
    ): String {
        if (isHome) return "Home Screen (Wallpaper)"
        val lowPkg = pkg.lowercase(Locale.US)
        val hasComposer = buttons.any { it.editable }
        return when {
            lowPkg.contains("orca") -> if (hasComposer) "Messenger Chat" else "Messenger Inbox"
            lowPkg.contains("facebook") -> "Facebook Feed / Screen"
            lowPkg.contains("instagram") -> if (content.any { it.contains("reel", true) }) "Instagram Reels" else "Instagram"
            lowPkg.contains("whatsapp") -> if (hasComposer) "WhatsApp Chat" else "WhatsApp Chats"
            lowPkg.contains("youtube") -> "YouTube"
            lowPkg.contains("chrome") -> "Chrome Browser"
            else -> if (hasComposer) "Input / Chat Screen" else "App Screen"
        }
    }

    fun isLauncherPackage(context: Context, pkg: String): Boolean {
        if (pkg.isBlank()) return false
        val low = pkg.lowercase(Locale.US)
        if (low.contains("launcher") || low.contains("trebuchet") || low.contains("miui.home") ||
            low.contains("sec.android.app.launcher") || low.contains("oneplus.launcher") ||
            low.contains("nexuslauncher") || low.contains("transsion.hilauncher")
        ) return true
        val now = System.currentTimeMillis()
        if (cachedLauncherPkgs.isEmpty() || now - launcherCacheAtMs > 120_000L) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            cachedLauncherPkgs = runCatching {
                context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                    .mapNotNull { it.activityInfo?.packageName }
                    .toSet()
            }.getOrDefault(emptySet())
            launcherCacheAtMs = now
        }
        return pkg in cachedLauncherPkgs
    }

    private fun resolveFriendlyAppName(context: Context, pkg: String): String {
        if (pkg.isBlank()) return "your screen"
        return when (pkg) {
            "com.facebook.katana" -> "Facebook"
            "com.facebook.lite" -> "Facebook Lite"
            "com.facebook.orca" -> "Messenger"
            "com.instagram.android" -> "Instagram"
            "com.instagram.lite" -> "Instagram Lite"
            "com.whatsapp" -> "WhatsApp"
            "com.google.android.youtube" -> "YouTube"
            else -> runCatching {
                val info = context.packageManager.getApplicationInfo(pkg, 0)
                context.packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
        }
    }

    internal fun setSnapshotForTest(snapshot: LiveScreenSnapshot?) {
        latestSnapshot = snapshot
    }
}
