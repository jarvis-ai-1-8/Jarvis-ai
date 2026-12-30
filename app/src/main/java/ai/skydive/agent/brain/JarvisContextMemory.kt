package ai.skydive.agent.brain

import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.accessibility.UiNodeSnapshot
import java.util.Locale

/**
 * Visible interactive UI element / video card captured from the active phone screen
 * for natural ordinal & contextual follow-ups ("play the first result", "open the second one").
 */
data class VisibleScreenItem(
    val index1Based: Int,
    val nodeId: String,
    val title: String,
    val centerX: Float,
    val centerY: Float,
    val packageName: String
)

/**
 * Short-Term Conversational, Active-Task & Screen-Context Intelligence Memory for JARVIS.
 *
 * Solves:
 * - Multi-turn app continuity:
 *     `User: "Open YouTube"` -> `activeApp = YouTube`
 *     `User: "Play Mahabharat"` -> automatically routes to `YouTube` ("Mahabharat")!
 *     `User: "Search for AI news"` -> automatically searches inside `YouTube` ("AI news")!
 *     `User: "Play the first result"` / `"Play the second one"` -> taps the 1st / 2nd visible video card!
 * - Reference & pronoun resolution (`"play it again"`, `"search that on Google"`, `"open the second one"`).
 * - Efficient rolling conversation summarization (keeps LLM prompt tokens lean while retaining 10+ turns of context).
 * - Duplicate mutating instruction detection within a configurable dedup window.
 */
object JarvisContextMemory {

    private const val MAX_RECENT_TURNS = 10
    private const val SUMMARY_THRESHOLD_TURNS = 6
    private const val ACTIVE_APP_TTL_MS = 10 * 60_000L
    private const val DUPLICATE_CMD_WINDOW_MS = 2_200L

    data class TurnEntry(
        val timestampMs: Long,
        val userText: String,
        val assistantReply: String,
        val toolExecuted: String = "",
        val activeApp: String = ""
    )

    sealed class ContextualResolution {
        data class YouTubeAction(val query: String, val autoPlay: Boolean) : ContextualResolution()
        data class SpotifyOrMusicAction(val query: String, val appPackage: String?) : ContextualResolution()
        data class WebSearchAction(val query: String) : ContextualResolution()
        data class SelectOrdinalScreenItem(val ordinalIndex1Based: Int, val rawUtterance: String) : ContextualResolution()
        data class RewrittenCommand(val rewrittenText: String, val reason: String) : ContextualResolution()
    }

    private val lock = Any()
    private val turns = ArrayDeque<TurnEntry>()
    private var rollingSummary: String = ""

    @Volatile var activeAppName: String = ""
        private set
    @Volatile var activeAppPackage: String = ""
        private set
    @Volatile private var activeAppUpdatedAtMs: Long = 0L

    @Volatile var lastSearchQuery: String = ""
        private set
    @Volatile var lastMediaTitle: String = ""
        private set
    @Volatile private var visibleItems: List<VisibleScreenItem> = emptyList()
    @Volatile private var visibleItemsCapturedAtMs: Long = 0L

    @Volatile private var lastMutatingSignature: String = ""
    @Volatile private var lastMutatingAtMs: Long = 0L

    // Repeatable actions must NEVER be blocked by duplicate-instruction guard when spoken intentionally
    private val REPEATABLE_PREFIXES = listOf(
        "scroll", "swipe", "volume up", "volume down", "louder", "quieter",
        "brighter", "darker", "brightness up", "brightness down",
        "next", "previous", "back", "go back", "zoom", "skip"
    )

    private val ORDINAL_MAP: List<Pair<Regex, Int>> = listOf(
        Regex("""\b(first|1st|number\s+one|number\s+1|pehla|पहला|पहले)\b""", RegexOption.IGNORE_CASE) to 1,
        Regex("""\b(second|2nd|number\s+two|number\s+2|two|doosra|dusra|दूसरा|दूसरे)\b""", RegexOption.IGNORE_CASE) to 2,
        Regex("""\b(third|3rd|number\s+three|number\s+3|three|teesra|tisra|तीसरा|तीसरे)\b""", RegexOption.IGNORE_CASE) to 3,
        Regex("""\b(fourth|4th|number\s+four|number\s+4|four|chautha|चौथा)\b""", RegexOption.IGNORE_CASE) to 4,
        Regex("""\b(fifth|5th|number\s+five|number\s+5|five|panchwa|पाँचवाँ)\b""", RegexOption.IGNORE_CASE) to 5
    )

    private val ORDINAL_ACTION_VERBS = Regex(
        """^(?:play|open|watch|select|tap|click|choose|pick|show|start|run)\s+(?:on\s+)?(?:the\s+)?(.+?)$""",
        RegexOption.IGNORE_CASE
    )
    private val ORDINAL_TARGET_NOUNS = Regex(
        """\b(result|one|video|option|item|song|track|link|card|post|reel|short|वाला|वीडियो|रिज़ल्ट)\b""",
        RegexOption.IGNORE_CASE
    )

    private val GENERIC_SEARCH_REGEX = Regex(
        """^(?:search(?:\s+for)?|find|look\s+up|search\s+karo|dhundho|ढूंढो|सर्च\s+करो)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val GENERIC_PLAY_REGEX = Regex(
        """^(?:play|watch|stream|listen\s+to)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val DEVOTIONAL_EXPANSIONS = mapOf(
        "a devotional song" to "devotional bhajan songs",
        "devotional song" to "devotional bhajan songs",
        "devotional songs" to "devotional bhajan songs",
        "a bhajan" to "popular hindi bhajan",
        "bhajan" to "popular hindi bhajan",
        "a song" to "popular hit songs",
        "some music" to "relaxing music mix"
    )

    fun recordAppOpened(appName: String, packageName: String = "") {
        synchronized(lock) {
            activeAppName = appName.trim()
            activeAppPackage = packageName.trim().ifEmpty { inferPackageForName(appName) }
            activeAppUpdatedAtMs = System.currentTimeMillis()
        }
    }

    fun recordSearchOrMedia(query: String, appName: String = activeAppName, pkg: String = activeAppPackage) {
        synchronized(lock) {
            val clean = query.trim()
            if (clean.isNotEmpty()) {
                lastSearchQuery = clean
                lastMediaTitle = clean
            }
            if (appName.isNotBlank()) {
                activeAppName = appName
                activeAppPackage = pkg.ifEmpty { inferPackageForName(appName) }
                activeAppUpdatedAtMs = System.currentTimeMillis()
            }
        }
    }

    fun updateVisibleScreenItems(items: List<VisibleScreenItem>) {
        synchronized(lock) {
            visibleItems = items
            visibleItemsCapturedAtMs = System.currentTimeMillis()
        }
    }

    fun getVisibleScreenItems(): List<VisibleScreenItem> = synchronized(lock) { visibleItems }

    /**
     * Checks whether an identical non-repeatable mutating command was just dispatched within [windowMs].
     */
    fun isDuplicateMutatingInstruction(rawText: String, windowMs: Long = DUPLICATE_CMD_WINDOW_MS): Boolean {
        val norm = rawText.trim().lowercase(Locale.US).replace(Regex("[.?!।,\\s]+"), " ").trim()
        if (norm.isEmpty()) return false
        if (REPEATABLE_PREFIXES.any { norm.startsWith(it) }) return false
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (norm == lastMutatingSignature && now - lastMutatingAtMs < windowMs) {
                return true
            }
            lastMutatingSignature = norm
            lastMutatingAtMs = now
            return false
        }
    }

    fun recordTurn(userText: String, assistantReply: String, toolExecuted: String = "") {
        val u = userText.trim()
        val a = assistantReply.trim()
        if (u.isEmpty() && a.isEmpty()) return
        synchronized(lock) {
            turns.addLast(
                TurnEntry(
                    timestampMs = System.currentTimeMillis(),
                    userText = u.take(240),
                    assistantReply = a.take(240),
                    toolExecuted = toolExecuted.take(80),
                    activeApp = currentActiveAppLocked()
                )
            )
            if (turns.size > MAX_RECENT_TURNS) {
                val evicted = turns.removeFirst()
                // Compress older turns into a concise 1-line rolling summary to keep prompt token count small
                val piece = buildString {
                    append(evicted.userText.take(48))
                    if (evicted.toolExecuted.isNotBlank()) append("->").append(evicted.toolExecuted.take(28))
                }
                rollingSummary = if (rollingSummary.isEmpty()) {
                    piece
                } else {
                    "$rollingSummary | $piece".takeLast(320)
                }
            }
        }
    }

    /**
     * Compact context header (~25-60 tokens max) injected into Qwen/Gemma/Gemini so follow-ups
     * resolve naturally without bloating prefill latency.
     */
    fun buildCompactPromptContext(): String = synchronized(lock) {
        val app = currentActiveAppLocked()
        val parts = ArrayList<String>(4)
        if (app.isNotEmpty()) parts.add("ActiveApp=$app")
        if (lastSearchQuery.isNotEmpty()) parts.add("LastQuery=$lastSearchQuery")
        if (visibleItems.isNotEmpty() && System.currentTimeMillis() - visibleItemsCapturedAtMs < 90_000L) {
            val topTitles = visibleItems.take(3).joinToString("; ") { "#${it.index1Based}: ${it.title.take(38)}" }
            parts.add("VisibleResults=[$topTitles]")
        }
        if (rollingSummary.isNotEmpty() && turns.size >= SUMMARY_THRESHOLD_TURNS) {
            parts.add("PriorSummary=$rollingSummary")
        }
        parts.joinToString(" | ")
    }

    /**
     * Resolves conversational follow-ups, active-app context, and ordinal screen selections in <1 ms.
     */
    fun resolveContextualCommand(rawText: String): ContextualResolution? {
        val trimmed = rawText.trim().trimEnd('.', '?', '!', '।').trim()
        if (trimmed.isEmpty()) return null
        val low = trimmed.lowercase(Locale.US)

        // 1. Ordinal selection on visible screen results ("play the first result", "play the second one", "tap the third video")
        val ordinalIdx = extractOrdinalSelection(trimmed)
        if (ordinalIdx != null) {
            return ContextualResolution.SelectOrdinalScreenItem(ordinalIdx, trimmed)
        }

        val activeApp = synchronized(lock) { currentActiveAppLocked() }
        val activeLow = activeApp.lowercase(Locale.US)
        val liveFgPkg = SkydiveAccessibilityService.foregroundPackage().lowercase(Locale.US)
        val isYouTubeActive = activeLow.contains("youtube") && !activeLow.contains("music") ||
            (liveFgPkg.contains("com.google.android.youtube") && !liveFgPkg.contains("music"))
        val isMusicAppActive = activeLow.contains("spotify") || activeLow.contains("youtube music") ||
            liveFgPkg.contains("spotify") || liveFgPkg.contains("youtube.music")
        val isBrowserActive = activeLow.contains("chrome") || activeLow.contains("browser") ||
            liveFgPkg.contains("chrome")

        // 2. Follow-up "Search for <X>" without naming an app!
        //    - If YouTube is open -> searches YouTube (`auto_play = false` so results show & user can say "Play the first result"!)
        //    - If Spotify/YT Music is open -> plays/searches in music app
        //    - Otherwise -> executes direct web search (or YouTube search if query says "videos")
        if (!low.contains(" on youtube") && !low.contains(" in youtube") &&
            !low.contains(" on google") && !low.contains(" on maps") &&
            !low.contains(" play store") && !low.startsWith("search memory")
        ) {
            GENERIC_SEARCH_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { rawQ ->
                val resolvedQ = resolvePronounQuery(rawQ)
                return when {
                    isYouTubeActive || resolvedQ.lowercase(Locale.US).endsWith(" videos") ->
                        ContextualResolution.YouTubeAction(query = resolvedQ, autoPlay = false)
                    isMusicAppActive ->
                        ContextualResolution.SpotifyOrMusicAction(query = resolvedQ, appPackage = activeAppPackage.ifBlank { null })
                    isBrowserActive ->
                        ContextualResolution.WebSearchAction(query = resolvedQ)
                    else ->
                        ContextualResolution.WebSearchAction(query = resolvedQ)
                }
            }
        }

        // 3. Follow-up "Play <X>" when YouTube is already the active context!
        //    Example: User: "Open YouTube" -> JARVIS: "YouTube is open." -> User: "Play Mahabharat"
        //    Must play Mahabharat on YouTube (NOT local MediaStore audio!).
        //    Also handles "Play a devotional song" cleanly with concrete query expansion!
        if (!low.contains(" on spotify") && !low.contains(" on youtube") && !low.contains(" in youtube") &&
            low !in setOf("play music", "play", "play it again", "play last video")
        ) {
            GENERIC_PLAY_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { target ->
                val targetLow = target.lowercase(Locale.US)
                val expanded = DEVOTIONAL_EXPANSIONS[targetLow] ?: resolvePronounQuery(target)
                if (isYouTubeActive || targetLow.contains("devotional") || targetLow.contains("bhajan") ||
                    targetLow.contains("mahabharat") || targetLow.contains("ramayan") ||
                    targetLow.contains("episode") || targetLow.contains("trailer") || targetLow.contains("news")
                ) {
                    return ContextualResolution.YouTubeAction(query = expanded, autoPlay = true)
                }
            }
        }

        return null
    }

    fun extractOrdinalSelection(utterance: String): Int? {
        val clean = utterance.trim().trimEnd('.', '?', '!', '।').trim()
        val low = clean.lowercase(Locale.US)
        // Must look like an ordinal item pick ("play the first result", "play the second one", "open the 2nd video", "second one")
        val body = ORDINAL_ACTION_VERBS.matchEntire(clean)?.groupValues?.getOrNull(1)?.trim() ?: clean
        val hasTargetNoun = ORDINAL_TARGET_NOUNS.containsMatchIn(clean) ||
            low in setOf("first one", "second one", "third one", "the first one", "the second one", "the third one")
        if (!hasTargetNoun) return null
        // Avoid hijacking "click 2" badge reflex when user explicitly uses numbered HUD badge syntax without ordinal words
        for ((rx, idx) in ORDINAL_MAP) {
            if (rx.containsMatchIn(body)) return idx
        }
        return null
    }

    /**
     * Extracts ranked visible clickable items/videos from a live UI tree snapshot in top-to-bottom reading order.
     */
    fun extractRankedItemsFromNodes(
        nodes: List<UiNodeSnapshot>,
        foregroundPkg: String,
        screenW: Int,
        screenH: Int
    ): List<VisibleScreenItem> {
        val skipChrome = setOf(
            "search", "navigate up", "home", "shorts", "subscriptions", "you", "library",
            "notifications", "cast", "more options", "action menu", "subscribe", "filter",
            "all", "videos", "unwatched", "watched", "recently uploaded", "live",
            "clear", "voice search", "close", "dismiss", "cancel", "back", "filters", "youtube"
        )
        val candidates = nodes.filter { n ->
            val lbl = n.label.trim()
            val low = lbl.lowercase(Locale.US)
            val w = n.rightPx - n.leftPx
            val h = n.bottomPx - n.topPx
            val inBand = n.topPx >= (screenH * 0.12).toInt() && n.bottomPx <= (screenH * 0.93).toInt()
            val sizable = w >= (screenW * 0.24).toInt() && h >= 40
            !n.editable && !n.password && inBand && sizable &&
                lbl.length >= 4 && low !in skipChrome &&
                !low.startsWith("search ") && !low.contains("more options") && !low.contains("sponsored")
        }.sortedBy { it.topPx }

        val distinct = ArrayList<VisibleScreenItem>()
        for (n in candidates) {
            // Collapse sibling sub-views belonging to the same card row (within 48px vertical center)
            val duplicateRow = distinct.any { kotlin.math.abs(it.centerY - n.centerY) < 48f }
            if (!duplicateRow) {
                distinct.add(
                    VisibleScreenItem(
                        index1Based = distinct.size + 1,
                        nodeId = n.id,
                        title = n.label.trim().take(90),
                        centerX = n.centerX,
                        centerY = n.centerY,
                        packageName = foregroundPkg
                    )
                )
            }
            if (distinct.size >= 8) break
        }
        if (distinct.isNotEmpty()) {
            updateVisibleScreenItems(distinct)
        }
        return distinct
    }

    private fun resolvePronounQuery(rawQuery: String): String {
        val low = rawQuery.trim().lowercase(Locale.US)
        if (low in setOf("it", "that", "this", "same", "that topic", "him", "her")) {
            val fallback = lastSearchQuery.ifBlank { RichExplanationHub.lastTopicTitle }
            if (fallback.isNotBlank()) return fallback
        }
        return rawQuery.trim()
    }

    private fun currentActiveAppLocked(): String {
        if (activeAppName.isNotEmpty() && System.currentTimeMillis() - activeAppUpdatedAtMs <= ACTIVE_APP_TTL_MS) {
            return activeAppName
        }
        val fg = SkydiveAccessibilityService.foregroundPackage()
        return when {
            fg.contains("com.google.android.youtube.music") -> "YouTube Music"
            fg.contains("com.google.android.youtube") -> "YouTube"
            fg.contains("com.spotify.music") -> "Spotify"
            fg.contains("com.android.chrome") -> "Chrome"
            fg.contains("com.whatsapp") -> "WhatsApp"
            fg.contains("com.android.settings") -> "Settings"
            else -> ""
        }
    }

    private fun inferPackageForName(appName: String): String = when (appName.trim().lowercase(Locale.US)) {
        "youtube", "yt" -> "com.google.android.youtube"
        "youtube music", "yt music" -> "com.google.android.apps.youtube.music"
        "spotify" -> "com.spotify.music"
        "chrome" -> "com.android.chrome"
        "whatsapp" -> "com.whatsapp"
        "settings" -> "com.android.settings"
        "instagram" -> "com.instagram.android"
        "facebook" -> "com.facebook.katana"
        else -> ""
    }

    fun clear() {
        synchronized(lock) {
            turns.clear()
            rollingSummary = ""
            activeAppName = ""
            activeAppPackage = ""
            activeAppUpdatedAtMs = 0L
            lastSearchQuery = ""
            lastMediaTitle = ""
            visibleItems = emptyList()
            visibleItemsCapturedAtMs = 0L
            lastMutatingSignature = ""
            lastMutatingAtMs = 0L
        }
    }
}
