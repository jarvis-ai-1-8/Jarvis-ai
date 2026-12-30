package ai.skydive.agent.screen

import ai.skydive.agent.capabilities.CrossScriptMatcher
import java.util.Locale

/**
 * Universal confidence-ranked UI target resolver across all Android apps.
 *
 * Uses multi-source evidence (exact visible text, resource ID, content description,
 * semantic aliases across English/Hindi/Hinglish, clickable parent relationships,
 * cross-script phonetic matching, and spoken PDF/book title token matching) with
 * hard safety exclusions and ambiguity separation.
 */
object ScreenTargetResolver {

    const val MIN_CONFIDENCE_SCORE = 72
    const val MIN_SEPARATION_MARGIN = 6

    sealed class Resolution {
        data class Found(val target: Candidate, val allCandidates: List<Candidate>) : Resolution()
        data class Ambiguous(val candidates: List<Candidate>) : Resolution()
        data class NotFound(val reason: String) : Resolution()
    }

    data class Candidate(
        val element: ScreenElement,
        val actionElement: ScreenElement,
        val score: Int,
        val evidence: String
    ) {
        val bounds: IntRect get() = actionElement.bounds
    }

    enum class TargetKind {
        BUTTON,
        NAVIGATION_TAB,
        CATEGORY_FOLDER,
        DOCUMENT_FILE,
        CHAT_ROW,
        SEND
    }

    private val ROLE_TAIL = Regex(
        """(?i)(?:[,\s]+(?:button|icon|tab|option|menu item|folder|बटन|टैब|ऑप्शन|विकल्प|आइकन|आइकॉन|फोल्डर|फ़ोल्डर)|,\s*(?:selected|not selected|[0-9०-९]+\s*of\s*[0-9०-९]+))+$"""
    )
    private val BADGE_TAIL = Regex(
        """(?i)(?:\n|\s*[,•·:]\s*|\s+\()\s*[0-9०-९,]+\s*(?:new|unread|items?|files?|photos?|videos?|apps?|फ़ाइलें|फाइलें)?\)?$"""
    )
    private val LEADING_COUNT = Regex("""^[0-9०-९,]+\s+""")
    private val NUMERIC_ONLY = Regex("""^[0-9०-९,.\s]+$""")
    private val FILE_EXT = Regex("""\.(?:pdf|docx?|xlsx?|pptx?|txt|odt|csv|rtf|epub|zip|apk)$""", RegexOption.IGNORE_CASE)
    private val TOKEN_SPLIT = Regex("""[^\p{L}\p{M}\p{N}]+""")
    private val DESTRUCTIVE_WORDS = Regex(
        """(?i)(?:^|[\s,_/])(?:delete|remove|uninstall|trash|erase|overflow|more|menu|checkbox|check_box|rename|share|send|move|copy|favorite|star|डिलीट|हटाओ|भेजें|भेजो)(?:$|[\s,_/])"""
    )
    private val FILLER_TOKENS = setOf(
        "the", "a", "an", "of", "and", "in", "on", "to", "for", "with", "by", "my", "this", "that",
        "book", "ebook", "pdf", "epub", "file", "document", "folder", "wala", "wali", "wale",
        "ka", "ki", "ke", "ko", "pe", "par", "open", "click", "tap", "press", "kholo", "karo",
        "wali", "किताब", "बुक", "फाइल", "फ़ाइल", "वाला", "वाली", "वाले", "को", "पर", "पे", "का", "की", "के"
    )
    private val ID_PREFIX = Regex("""^(?:btn|button|tab|icon|menu_item|action|nav|item)_+""")

    private val SEMANTIC_ALIASES: List<Set<String>> = listOf(
        setOf("documents", "document", "docs", "डॉक्यूमेंट", "डॉक्यूमेंट्स", "डाक्यूमेंट्स", "डॉक्युमेंट", "दस्तावेज", "दस्तावेज़"),
        setOf("videos", "video", "वीडियो", "वीडियोज", "वीडियोज़", "विडियो"),
        setOf("audio", "music", "ऑडियो", "म्यूजिक", "म्यूज़िक"),
        setOf("photos", "photo", "images", "image", "pictures", "फोटो", "फ़ोटो", "तस्वीरें"),
        setOf("downloads", "download", "डाउनलोड", "डाउनलोड्स", "डॉउनलोड"),
        setOf("archives", "archive", "zip", "आर्काइव"),
        setOf("apks", "apk", "एपीके"),
        setOf("apps", "app", "ऐप्स"),
        setOf("all files", "internal storage"),
        setOf("sd card", "sdcard"),
        setOf("reels", "reel", "clips", "clips_tab", "reels_tab", "shorts", "रील", "रील्स", "शॉर्ट्स"),
        setOf("messages", "message", "inbox", "direct", "direct messages", "dm", "chats", "chat", "मैसेज", "मेसेज", "संदेश", "चैट"),
        setOf("settings", "setting", "सेटिंग", "सेटिंग्स"),
        setOf("profile", "my profile", "your profile", "प्रोफाइल", "प्रोफ़ाइल"),
        setOf("search", "explore", "find", "सर्च", "खोजें", "खोज"),
        setOf("home", "feed", "होम"),
        setOf("about", "अबाउट"),
        setOf("paste", "पेस्ट"),
        setOf("0", "zero", "ज़ीरो", "जीरो", "शून्य", "०"),
        setOf("ok", "okay", "got it", "ठीक है", "ओके")
    )

    private val REEL_EXCLUDE_IDS = setOf(
        "profile_tab", "tab_profile", "profile_tab_button", "direct_tab", "direct_inbox_tab", "action_bar_inbox_button"
    )
    private val PROFILE_EXCLUDE_IDS = setOf(
        "clips_tab", "reels_tab", "tab_reels", "tab_clips", "direct_tab", "direct_inbox_tab"
    )
    private val REEL_RESOURCE_IDS = setOf(
        "clips_tab", "reels_tab", "reel_tab", "tab_reels", "tab_clips", "clips_tab_button", "reels_tab_button"
    )
    private val INBOX_RESOURCE_IDS = setOf(
        "direct_tab", "direct_inbox_tab", "direct_inbox_button", "action_bar_inbox_button", "action_bar_direct_button", "messages_tab", "tab_direct", "inbox_tab"
    )
    private val PROFILE_RESOURCE_IDS = setOf(
        "profile_tab", "tab_profile", "profile_tab_button", "profile_tab_icon", "profile_tab_avatar"
    )

    fun canonicalAlias(raw: String): String? {
        val clean = normalizeNavLabel(raw)
        if (clean.isEmpty()) return null
        return SEMANTIC_ALIASES.firstOrNull { clean in it }?.first()
    }

    fun normalizeNavLabel(raw: String): String {
        var s = raw.lowercase(Locale.US).trim()
        s = s.replace('\n', ' ').replace(Regex("""\s+"""), " ")
        s = s.replace(ROLE_TAIL, "").trim()
        // Never strip extensions from actual filenames like "Documents.pdf"
        if (!FILE_EXT.containsMatchIn(s)) {
            s = s.replace(BADGE_TAIL, "").trim()
            s = s.replace(LEADING_COUNT, "").trim()
            s = s.replace(ROLE_TAIL, "").trim()
        }
        return s.replace("एंटरप्रेन्योर", "entrepreneur")
            .replace("एंटरप्रेन्यूर", "entrepreneur")
            .replace("एंटरप्रेन्योरशिप", "entrepreneurship")
            .replace("माइंड", "mind")
            .trim()
    }

    fun normalizeResourceId(resId: String): String =
        resId.substringAfterLast('/', resId)
            .lowercase(Locale.US)
            .replaceFirst(ID_PREFIX, "")
            .replace('_', ' ')
            .trim()

    fun contentTokens(raw: String): List<String> =
        raw.lowercase(Locale.US)
            .replace("एंटरप्रेन्योर", "entrepreneur")
            .replace("एंटरप्रेन्यूर", "entrepreneur")
            .replace("एंटरप्रेन्योरशिप", "entrepreneurship")
            .replace("माइंड", "mind")
            .replace(TOKEN_SPLIT, " ")
            .trim()
            .split(' ')
            .filter { it.isNotBlank() && it !in FILLER_TOKENS && it != "pdf" && it != "epub" }

    fun resolve(
        snapshot: ScreenSnapshot,
        rawQuery: String,
        kind: TargetKind = TargetKind.BUTTON,
        zoneHint: String = "",
        penalties: Map<String, Int> = emptyMap()
    ): Resolution {
        val query = rawQuery.trim()
        if (query.isEmpty()) return Resolution.NotFound("empty_query")

        val qLow = query.lowercase(Locale.US)
        val qNav = normalizeNavLabel(query)
        val qAlias = canonicalAlias(query)
        val qTokens = contentTokens(query)
        val isFileQuery = kind == TargetKind.DOCUMENT_FILE || FILE_EXT.containsMatchIn(qLow)
        val isCategoryQuery = kind == TargetKind.CATEGORY_FOLDER || (!isFileQuery && qAlias in setOf(
            "documents", "videos", "audio", "photos", "downloads", "archives", "apks", "apps", "all files", "sd card"
        ))
        val wantsReels = qAlias == "reels"
        val wantsProfile = qAlias == "profile"
        val wantsMessages = qAlias == "messages"

        val candidates = ArrayList<Candidate>()
        val byIndex = snapshot.elements.associateBy { it.index }

        for (el in snapshot.elements) {
            if (!el.visible || el.password || !el.enabled || !el.bounds.isValid) continue
            if (el.editable && kind != TargetKind.SEND) continue
            if (el.scrollable && !el.clickable) continue

            val rawText = el.text.trim()
            val rawDesc = el.contentDescription.trim()
            val shortRes = el.shortResourceId.lowercase(Locale.US)
            val normText = normalizeNavLabel(rawText)
            val normDesc = normalizeNavLabel(rawDesc)
            val normRes = normalizeResourceId(el.resourceId)
            val combinedRaw = "$rawText $rawDesc $shortRes".lowercase(Locale.US)

            // Safety exclusions: never confuse Delete/Share/Overflow with navigation or category folders.
            if ((isCategoryQuery || kind == TargetKind.NAVIGATION_TAB) &&
                DESTRUCTIVE_WORDS.containsMatchIn(shortRes) && shortRes !in INBOX_RESOURCE_IDS
            ) continue
            if ((isCategoryQuery || kind == TargetKind.NAVIGATION_TAB) &&
                !DESTRUCTIVE_WORDS.containsMatchIn(qLow) &&
                DESTRUCTIVE_WORDS.containsMatchIn("$normText $normDesc") &&
                !(wantsMessages && shortRes in INBOX_RESOURCE_IDS)
            ) continue
            // Never pick an individual file like "Documents.pdf" when asking for the Documents category.
            if (isCategoryQuery && (FILE_EXT.containsMatchIn(rawText) || FILE_EXT.containsMatchIn(rawDesc))) continue
            // Hard anti-confusion: Reels vs Profile vs Messages.
            if (wantsReels && (shortRes in REEL_EXCLUDE_IDS || normText == "profile" || normDesc == "profile")) continue
            if (wantsProfile && (shortRes in PROFILE_EXCLUDE_IDS || normText == "reels" || normDesc == "reels")) continue

            var score = 0
            var evidence = ""

            when {
                isFileQuery -> {
                    score = scoreFileMatch(qLow, qTokens, rawText.ifBlank { rawDesc })
                    if (score > 0) evidence = "file_match"
                }
                else -> {
                    // 1. Exact visible text / resource ID / content description
                    if (rawText.isNotEmpty() && rawText.equals(query, ignoreCase = true)) {
                        score = 100; evidence = "exact_text"
                    } else if (shortRes.isNotEmpty() && (shortRes == qLow || normRes == qNav)) {
                        score = 98; evidence = "exact_res_id"
                    } else if (wantsReels && shortRes in REEL_RESOURCE_IDS) {
                        score = 98; evidence = "reels_res_id"
                    } else if (wantsMessages && shortRes in INBOX_RESOURCE_IDS) {
                        score = 98; evidence = "inbox_res_id"
                    } else if (wantsProfile && shortRes in PROFILE_RESOURCE_IDS) {
                        score = 98; evidence = "profile_res_id"
                    } else if (rawDesc.isNotEmpty() && rawDesc.equals(query, ignoreCase = true)) {
                        score = 96; evidence = "exact_content_desc"
                    } else if (qNav.isNotEmpty() && (normText == qNav || normDesc == qNav)) {
                        score = 90; evidence = "normalized_title"
                    } else if (qAlias != null && (canonicalAlias(normText) == qAlias || canonicalAlias(normDesc) == qAlias)) {
                        score = 94; evidence = "semantic_alias"
                    } else {
                        // Never allow "Search history" to match "Search", or "Send money" to match "Send"
                        val candidateLabel = normText.ifBlank { normDesc }.ifBlank { normRes }
                        if (candidateLabel.isNotBlank() && qAlias !in setOf("send", "delete", "pay") &&
                            !candidateLabel.startsWith("un$qNav") && !candidateLabel.startsWith("dis$qNav")
                        ) {
                            val cross = CrossScriptMatcher.scoreCrossScriptMatch(query, candidateLabel)
                            val tokenHit = isCategoryQuery && qTokens.size == 1 &&
                                contentTokens(candidateLabel).any { it == qTokens[0] }
                            if (cross >= 0.88f && (qNav.length >= 3 && (candidateLabel.startsWith("$qNav ") || candidateLabel.endsWith(" $qNav")) || tokenHit)) {
                                score = 85; evidence = "cross_script"
                            } else if (cross >= 0.90f && candidateLabel.any { it in '\u0900'..'\u097F' } != qLow.any { it in '\u0900'..'\u097F' }) {
                                score = 85; evidence = "cross_script_bilingual"
                            }
                        }
                    }
                }
            }

            if (score <= 0) continue

            // Resolve actual actionable target (self or clickable parent within sane size bounds).
            val actionEl = resolveActionElement(el, byIndex, snapshot.screenHeight)
            if (actionEl == null) {
                // Keep non-clickable label candidate only if it has valid text bounds for L2 gesture fallback.
                if (el.effectiveLabel.isBlank() || el.bounds.height > snapshot.screenHeight * 0.45f) continue
            }
            val finalAction = actionEl ?: el
            if (finalAction !== el) {
                // If promoting a non-clickable child label to its clickable parent, verify parent isn't destructive.
                if ((isCategoryQuery || kind == TargetKind.NAVIGATION_TAB) &&
                    DESTRUCTIVE_WORDS.containsMatchIn(finalAction.shortResourceId) &&
                    finalAction.shortResourceId.lowercase(Locale.US) !in INBOX_RESOURCE_IDS
                ) continue
                score = if (score >= 90) maxOf(92, score - 2) else score
                evidence = "$evidence+parent"
            }

            // Positional bonuses matching user hints (never override hard exclusions).
            if (zoneHint.equals("bottom", true) && finalAction.bounds.centerY >= snapshot.screenHeight * 0.72f) score += 4
            if (zoneHint.equals("top", true) && finalAction.bounds.centerY <= snapshot.screenHeight * 0.20f) score += 4
            if (wantsReels && finalAction.bounds.centerY >= snapshot.screenHeight * 0.74f) score += 4
            if (wantsProfile && finalAction.bounds.centerY >= snapshot.screenHeight * 0.74f) score += 4
            if (el.isActionable) score += 2
            if (kind == TargetKind.CATEGORY_FOLDER && finalAction.bounds.width > snapshot.screenWidth * 0.90f) score -= 12

            val penaltyKey = "${snapshot.packageName.lowercase(Locale.US)}|${finalAction.shortResourceId}|${finalAction.effectiveLabel.take(32)}"
            score += (penalties[penaltyKey] ?: 0)
            if (score < MIN_CONFIDENCE_SCORE) continue

            candidates.add(Candidate(el, finalAction, score, evidence))
        }

        if (candidates.isEmpty()) return Resolution.NotFound("no_match_above_threshold")

        // Deduplicate candidates resolving to the same actionElement (keep highest score per control).
        val deduped = candidates
            .groupBy { it.actionElement.index }
            .values
            .map { group -> group.maxBy { it.score } }
            .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.bounds.area })

        // Collapse strictly nested duplicates representing the exact same visual control.
        val distinct = ArrayList<Candidate>()
        for (cand in deduped) {
            val nestedTwin = distinct.firstOrNull { existing ->
                (existing.bounds.encloses(cand.bounds) || cand.bounds.encloses(existing.bounds)) &&
                    (existing.evidence.startsWith(cand.evidence.substringBefore('+')) ||
                        normalizeNavLabel(existing.element.effectiveLabel) == normalizeNavLabel(cand.element.effectiveLabel))
            }
            if (nestedTwin == null) {
                distinct.add(cand)
            }
        }

        val top = distinct.first()
        val second = distinct.getOrNull(1)
        return if (second != null && (top.score - second.score) < MIN_SEPARATION_MARGIN) {
            Resolution.Ambiguous(distinct.take(4))
        } else {
            Resolution.Found(top, distinct)
        }
    }

    /**
     * Matches spoken book/PDF titles against displayed filenames with underscores/dots/hyphens,
     * e.g. "Entrepreneur wali book" -> "The_Entrepreneur_Mind_100_Essential_Beliefs_Characteristics.pdf".
     */
    fun scoreFileMatch(queryLower: String, queryTokens: List<String>, displayedName: String): Int {
        val rawLow = displayedName.trim().lowercase(Locale.US)
        if (rawLow.isEmpty()) return 0
        val cleanQuery = queryLower.trim()
        if (rawLow == cleanQuery) return 100
        if (FILE_EXT.containsMatchIn(cleanQuery) && rawLow.startsWith(cleanQuery)) return 96

        val baseNoExt = rawLow.replace(FILE_EXT, "")
        val docTokens = contentTokens(baseNoExt)
        if (docTokens.isEmpty() || queryTokens.isEmpty()) return 0

        if (docTokens == queryTokens) return 96
        if (queryTokens.size <= docTokens.size && docTokens.windowed(queryTokens.size).any { it == queryTokens }) {
            return 90
        }

        var matched = 0
        var phoneticMatched = 0
        for (qt in queryTokens) {
            if (docTokens.any { dt -> dt == qt || (qt.length >= 4 && dt.startsWith(qt)) }) {
                matched++
            } else if (qt.length >= 4 && docTokens.any { dt ->
                    CrossScriptMatcher.scoreCrossScriptMatch(qt, dt) >= 0.85f
                }
            ) {
                phoneticMatched++
            }
        }
        val totalHit = matched + phoneticMatched
        if (totalHit == 0) return 0
        val ratio = totalHit.toFloat() / queryTokens.size.toFloat()
        return when {
            matched == queryTokens.size -> 88
            ratio >= 0.75f -> 84
            ratio >= 0.50f && queryTokens.size == 1 && queryTokens[0].length >= 5 -> 82
            else -> 0
        }
    }

    private fun resolveActionElement(
        el: ScreenElement,
        byIndex: Map<Int, ScreenElement>,
        screenHeight: Int
    ): ScreenElement? {
        if (el.isActionable && !el.scrollable && !el.editable) return el
        var curIdx = el.parentClickableIndex
        var hops = 0
        while (curIdx >= 0 && hops < 6) {
            val parent = byIndex[curIdx] ?: break
            if (parent.isActionable && !parent.scrollable && !parent.editable && !parent.password &&
                parent.bounds.height in 3..(screenHeight * 0.55f).toInt() &&
                parent.bounds.encloses(el.bounds) &&
                (parent.effectiveLabel.isBlank() ||
                    NUMERIC_ONLY.matches(parent.effectiveLabel) ||
                    normalizeNavLabel(parent.effectiveLabel) == normalizeNavLabel(el.effectiveLabel) ||
                    canonicalAlias(parent.effectiveLabel) == canonicalAlias(el.effectiveLabel))
            ) {
                return parent
            }
            curIdx = parent.parentClickableIndex
            hops++
        }
        return null
    }
}
