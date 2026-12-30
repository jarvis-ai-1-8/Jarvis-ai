package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.capabilities.CrossScriptMatcher
import java.util.Locale

/**
 * High-IQ domain semantic scorer for reliable live node re-binding across
 * Instagram, YouTube, Telegram, Facebook, WhatsApp, and Contacts.
 *
 * Designed as a pure Kotlin object so scoring rules are 100% unit-testable
 * on JVM without Android framework mocks.
 */
object SemanticNodeScorer {

    /** Optional hook populated by Module 6 (MistakeRulesEngine) for hard -600 vetoes and +160 boosts. */
    @Volatile
    var externalScorerAdjuster: ((appPkg: String, query: String, node: UiNodeSnapshot) -> Int)? = null

    /** Optional hook populated by Module 6 (MistakeRulesEngine) for deterministic goal/label redirection. */
    @Volatile
    var externalRedirector: ((appPkg: String, query: String) -> String?)? = null

    private val REEL_QUERY_RE = Regex("""\b(?:reels?|shorts?|clips?)\b|रील्स|रील|शॉर्ट्स|शॉर्ट""", RegexOption.IGNORE_CASE)
    private val REEL_SUB_ACTION_RE = Regex("""\b(?:comment|comments|like|share|save|follow|caption|audio|music|pause|play|mute|unmute|next|prev|previous|download|report)\b|कमेंट|लाइक|शेयर|फॉलो|म्यूट|अगला|पिछला""", RegexOption.IGNORE_CASE)
    private val REEL_EXCLUDE_TOKENS = listOf(
        "direct", "message", "messenger", "inbox", "chat_tab", "dm_", "camera", "profile", "avatar"
    )
    private val REEL_BOOST_IDS = listOf(
        "clips_tab", "reels_tab", "tab_clips", "reel_tab", "shorts_tab", "tab_reels", "shorts_pivot"
    )

    private val SUBSCRIBE_QUERY_RE = Regex("""\bsubscribe(?:d|r)?\b|सब्सक्राइब|सदस्यता""", RegexOption.IGNORE_CASE)
    private val UNSUBSCRIBE_RE = Regex("""\bunsubscribe\b|अनसब्सक्राइब""", RegexOption.IGNORE_CASE)
    private val BELL_QUERY_RE = Regex("""\b(?:bell|notification|notifications|alerts?)\b|घंटी|नोटिफिकेशन""", RegexOption.IGNORE_CASE)
    private val SEARCH_QUERY_RE = Regex("""\b(?:search|find|explore)\b|खोजें|खोज|सर्च""", RegexOption.IGNORE_CASE)
    private val CALL_QUERY_RE = Regex("""\b(?:call|dial|phone)\b|कॉल|फोन|फ़ोन""", RegexOption.IGNORE_CASE)
    private val VIDEO_CALL_QUERY_RE = Regex("""\bvideo\s*call\b|वीडियो\s*कॉल""", RegexOption.IGNORE_CASE)
    private val NEGATIVE_CALL_TOKENS = listOf("cancel", "end call", "hang up", "decline", "reject", "cut call")

    fun resolveEffectiveQuery(appPackage: String, rawQuery: String): String {
        val clean = rawQuery.trim()
        if (clean.isEmpty()) return clean
        return externalRedirector?.invoke(appPackage, clean)?.takeIf { it.isNotBlank() } ?: clean
    }

    fun scoreSemanticMatch(
        query: String,
        node: UiNodeSnapshot,
        screenH: Int,
        appPackage: String = ""
    ): Int = scoreSemanticMatchForApp(appPackage, query, node, screenH)

    fun scoreSemanticMatchForApp(
        appPackage: String,
        query: String,
        node: UiNodeSnapshot,
        screenH: Int
    ): Int {
        if (node.password) return -1000
        val qRaw = query.trim()
        if (qRaw.isEmpty()) return -100

        val qLow = qRaw.lowercase(Locale.US)
        val lblLow = node.label.trim().lowercase(Locale.US)
        val hintLow = node.hint.trim().lowercase(Locale.US)
        val fullResLow = node.viewIdResourceName.trim().lowercase(Locale.US)
        val shortResLow = fullResLow.substringAfterLast('/', fullResLow)
        val combinedMeta = "$lblLow $hintLow $shortResLow"
        val yNorm = if (screenH > 0) (node.centerY / screenH.toFloat()).coerceIn(0f, 1f) else node.normCenterY

        val wantsChat = ScreenCommands.isChatControl(qLow)
        if (wantsChat && ScreenCommands.shared(node)) return -1000
        var score = 0
        var domainMatched = false
        var hardExcluded = false

        // 1. Instagram Reels / YouTube Shorts tab vs Direct Messages / Inbox / Profile
        val isReelSubAction = REEL_SUB_ACTION_RE.containsMatchIn(qLow)
        if (REEL_QUERY_RE.containsMatchIn(qLow) && isReelSubAction) {
            if (REEL_BOOST_IDS.any { shortResLow.contains(it) }) {
                score = -80
                hardExcluded = true
            } else {
                val actionHits = REEL_SUB_ACTION_RE.findAll(qLow).map { it.value.lowercase(Locale.US) }.toList()
                val matchesAction = actionHits.any { act ->
                    lblLow.contains(act) || hintLow.contains(act) || shortResLow.contains(act)
                }
                if (matchesAction) {
                    score += 110
                    domainMatched = true
                }
            }
        } else if (REEL_QUERY_RE.containsMatchIn(qLow)) {
            val isExcluded = REEL_EXCLUDE_TOKENS.any { tok ->
                shortResLow.contains(tok) || (lblLow.isNotEmpty() && lblLow.contains(tok.trimEnd('_')))
            }
            if (isExcluded) {
                score = -100
                hardExcluded = true
            } else {
                val hasReelId = REEL_BOOST_IDS.any { shortResLow.contains(it) }
                val hasReelLabel = REEL_QUERY_RE.containsMatchIn(lblLow)
                if (hasReelId) {
                    score += 95
                    domainMatched = true
                }
                if (hasReelLabel) {
                    score += 60
                    domainMatched = true
                }
                if (yNorm >= 0.72f && (hasReelId || hasReelLabel)) {
                    score += 35
                } else if (!hasReelId && !hasReelLabel) {
                    score -= 40
                }
            }
        }

        // 2. YouTube Subscribe vs Unsubscribe vs Bell / Notification Toggle
        val isBellQuery = BELL_QUERY_RE.containsMatchIn(qLow)
        val wantsUnsubscribe = UNSUBSCRIBE_RE.containsMatchIn(qLow)
        val isSubscribeQuery = SUBSCRIBE_QUERY_RE.containsMatchIn(qLow) && !isBellQuery && !wantsUnsubscribe
        if (!hardExcluded && isSubscribeQuery) {
            if (shortResLow.contains("notification_toggle") || shortResLow.contains("subscription_notification") ||
                lblLow.contains("notification") || lblLow.contains("bell") || lblLow.contains("घंटी") ||
                UNSUBSCRIBE_RE.containsMatchIn(lblLow)
            ) {
                score = -100
                hardExcluded = true
            } else {
                if (shortResLow.contains("subscribe_button") || shortResLow == "subscribe") {
                    score += 95
                    domainMatched = true
                }
                if (lblLow == "subscribe" || lblLow.startsWith("subscribe ") || lblLow.contains("सब्सक्राइब") || lblLow.contains("सदस्यता")) {
                    score += 65
                    domainMatched = true
                }
            }
        }
        if (!hardExcluded && isBellQuery) {
            val isBellId = shortResLow.contains("notification_toggle") ||
                shortResLow.contains("subscription_notification") ||
                shortResLow.contains("notification_bell") ||
                shortResLow.contains("menu_notifications")
            val isBellLbl = BELL_QUERY_RE.containsMatchIn(lblLow)
            if (!isBellId && !isBellLbl && shortResLow.contains("subscribe_button")) {
                score = -100
                hardExcluded = true
            } else {
                if (isBellId) {
                    score += 95
                    domainMatched = true
                }
                if (isBellLbl) {
                    score += 65
                    domainMatched = true
                }
            }
        }

        // 3. Search across Telegram, Instagram, YouTube, Contacts
        if (!hardExcluded && SEARCH_QUERY_RE.containsMatchIn(qLow)) {
            if (shortResLow.contains("menu_search") || shortResLow.contains("search_bar") ||
                shortResLow.contains("search_tab") || shortResLow.contains("action_search") ||
                shortResLow.contains("search_box") || shortResLow.contains("search_button") ||
                shortResLow.contains("search_edit") || shortResLow.contains("search") || shortResLow.contains("query")
            ) {
                score += 90
                domainMatched = true
            }
            if (node.editable) {
                score += 45
                domainMatched = true
            }
            if (yNorm <= 0.18f || yNorm >= 0.80f) {
                score += 15
            }
        }

        // 4. Calling / Dialing action
        if (!hardExcluded && CALL_QUERY_RE.containsMatchIn(qLow)) {
            val wantsVideo = VIDEO_CALL_QUERY_RE.containsMatchIn(qLow)
            if (NEGATIVE_CALL_TOKENS.any { lblLow.contains(it) || shortResLow.contains(it.replace(" ", "_")) }) {
                score = -100
                hardExcluded = true
            } else if (!wantsVideo && (lblLow.contains("video call") || shortResLow.contains("video_call"))) {
                score -= 60
            } else {
                if (shortResLow.contains("dial") || shortResLow.contains("call_btn") ||
                    shortResLow.contains("call_button") || shortResLow.contains("phone_button") ||
                    shortResLow.contains("floating_action_button") || shortResLow.contains("dialpad")
                ) {
                    score += 85
                    domainMatched = true
                }
                if (lblLow == "call" || lblLow == "dial" || lblLow.startsWith("call ") ||
                    lblLow.contains("कॉल") || lblLow.contains("dial")
                ) {
                    score += 55
                    domainMatched = true
                }
            }
        }

        if (wantsChat && !hardExcluded) {
            val inboxId = shortResLow in setOf("action_bar_inbox_button", "direct_inbox_tab",
                "inbox_tab", "messages_tab", "tab_chats", "chat_tab", "direct_tab", "messenger_tab")
            if (inboxId || ScreenCommands.isChatControl(lblLow)) {
                score += if (inboxId) 100 else 65
                domainMatched = true
            } else {
                return -100
            }
        }

        // 5. Generic lexical + cross-script matching (word-boundary safe for short tokens <= 4 chars)
        if (!hardExcluded) {
            // A substring inside another action (Follow / Unfollow) is not a match.
            val whole = Regex("""(?<![\p{L}\p{N}_])""" + Regex.escape(qLow) + """(?![\p{L}\p{N}_])""")
            val containsSafe = whole.containsMatchIn(lblLow) || whole.containsMatchIn(hintLow) ||
                whole.containsMatchIn(shortResLow)
            if (!domainMatched && listOf("un", "dis", "de").any { prefix ->
                    lblLow == prefix + qLow || lblLow.startsWith(prefix + qLow + " ")
                }) return -1000
            when {
                lblLow == qLow || hintLow == qLow || shortResLow == qLow -> score += 100
                lblLow.startsWith("$qLow ") || lblLow.endsWith(" $qLow") ||
                    shortResLow.startsWith("${qLow}_") || shortResLow.endsWith("_$qLow") -> score += 75
                containsSafe -> score += 55
                combinedMeta.isNotBlank() -> {
                    val cross = CrossScriptMatcher.scoreCrossScriptMatch(qLow, node.label.ifBlank { node.hint }.ifBlank { shortResLow })
                    if (cross >= 0.72f) {
                        score += (cross * 55f).toInt()
                    }
                }
            }
            if (node.clickable) score += 20
            if (node.editable && (qLow.contains("type") || qLow.contains("search") || qLow.contains("message") || qLow.contains("input"))) {
                score += 15
            }
        }

        // 6. Module 6 deterministic learned mistake rule adjustment (-600 veto / +160 boost)
        externalScorerAdjuster?.let { adj ->
            val adjustment = adj(appPackage, query, node)
            if (adjustment <= -500) return adjustment
            if (!hardExcluded) score += adjustment
        }

        if (!domainMatched && score <= 25 && !hardExcluded) {
            // Avoid selecting unrelated clickable containers solely because clickable=+20
            return score - 25
        }
        return score
    }

    fun areNodeAndLabelCompatibleForApp(
        appPackage: String,
        requestedLabel: String,
        candidateNode: UiNodeSnapshot,
        screenH: Int
    ): Boolean {
        if (candidateNode.password) return false
        val adj = externalScorerAdjuster?.invoke(appPackage, requestedLabel, candidateNode) ?: 0
        if (adj <= -300) return false
        if (requestedLabel.isBlank()) return true
        return scoreSemanticMatchForApp(appPackage, requestedLabel, candidateNode, screenH) >= 35
    }

    fun findBestSemanticNode(
        query: String,
        nodes: List<UiNodeSnapshot>,
        screenH: Int,
        appPackage: String = "",
        deadNodePenalties: Map<String, Long> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        minScore: Int = 40
    ): UiNodeSnapshot? {
        if (nodes.isEmpty()) return null
        val effectiveQuery = resolveEffectiveQuery(appPackage, query)
        if (effectiveQuery.isBlank()) return null

        val exactControls = nodes.filter {
            it.clickable && !it.password && it.label.trim().equals(effectiveQuery, true)
        }
        val pool = exactControls.ifEmpty { nodes }
        var best: UiNodeSnapshot? = null
        var bestScore = minScore - 1
        var ambiguous = false
        for (node in pool) {
            if (node.password) continue
            var s = scoreSemanticMatchForApp(appPackage, effectiveQuery, node, screenH)
            // Apply temporary dead-wrapper node penalty (-250 for 12s after silent no-op tap)
            val key = deadNodeKey(appPackage, node)
            val expireAt = deadNodePenalties[key]
            if (expireAt != null && nowMs < expireAt) {
                s -= 250
            }
            if (s > bestScore) {
                bestScore = s
                best = node
                ambiguous = false
            } else if (s == bestScore && best != null &&
                (best.leftPx != node.leftPx || best.topPx != node.topPx ||
                    best.rightPx != node.rightPx || best.bottomPx != node.bottomPx)) {
                ambiguous = true
            }
        }
        return if (ambiguous) null else best
    }

    fun deadNodeKey(appPackage: String, node: UiNodeSnapshot): String =
        "${appPackage.lowercase(Locale.US)}|${node.viewIdResourceName.substringAfterLast('/')}|${node.label.take(40)}|${(node.normCenterX * 100).toInt()},${(node.normCenterY * 100).toInt()}"
}
