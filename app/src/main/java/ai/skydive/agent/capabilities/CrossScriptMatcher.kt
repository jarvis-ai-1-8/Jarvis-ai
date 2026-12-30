package ai.skydive.agent.capabilities

import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Clean-room 64-bit (`arm64-v8a`) Cross-Script Phonetic Consonant-Skeleton Matcher,
 * 0..1000 Normalized Coordinate Mapper, and `snapRect` IoU Accessibility Grounder.
 *
 * Matches spoken/typed Hindi (Devanagari), Hinglish, and English queries against
 * on-screen UI labels in <0.3 ms without an LLM roundtrip:
 *   - toConsonantSkeleton("युवराज")   == "yvrj"  == toConsonantSkeleton("Yuvraj")
 *   - toConsonantSkeleton("स्काईडाइव") == "skdv"  == toConsonantSkeleton("Skydive")
 *   - toConsonantSkeleton("फेसबुक")   == "fsbk"  == toConsonantSkeleton("Facebook")
 *   - toConsonantSkeleton("मैसेज")     == "msj"   == toConsonantSkeleton("Message")
 */
object CrossScriptMatcher {

    const val NORM_GRID_MAX = 1000

    private val FILLER_STOPWORDS = setOf(
        "the", "a", "an", "to", "in", "on", "at", "for", "of", "please", "pls",
        "open", "click", "tap", "press", "button", "icon", "tab",
        "wala", "wali", "wale", "ka", "ki", "ke", "ko", "me", "mein", "par", "pe", "se",
        "karo", "kijiye", "dabao", "kholo", "जाओ", "पर", "को", "का", "की", "के", "में", "वाला", "वाली", "वाले"
    )

    data class BoundsCandidate(
        val id: String,
        val label: String,
        val rect: Rect,
        val clickable: Boolean = true
    )

    data class MatchScore(
        val id: String,
        val label: String,
        val score: Float,
        val exactSkeleton: Boolean
    )

    /**
     * Converts `0..1000` normalized X coordinate to clamped physical display pixel X.
     */
    fun norm1000ToPixelX(normX: Int, screenWidthPx: Int): Float {
        val safeW = screenWidthPx.coerceAtLeast(1)
        val clamped = normX.coerceIn(0, NORM_GRID_MAX)
        return ((clamped + 0.5f) * safeW / NORM_GRID_MAX.toFloat()).coerceIn(0f, (safeW - 1).toFloat())
    }

    /**
     * Converts `0..1000` normalized Y coordinate to clamped physical display pixel Y.
     */
    fun norm1000ToPixelY(normY: Int, screenHeightPx: Int): Float {
        val safeH = screenHeightPx.coerceAtLeast(1)
        val clamped = normY.coerceIn(0, NORM_GRID_MAX)
        return ((clamped + 0.5f) * safeH / NORM_GRID_MAX.toFloat()).coerceIn(0f, (safeH - 1).toFloat())
    }

    /**
     * Converts physical display pixel coordinate back to `0..1000` normalized space.
     */
    fun pixelToNorm1000(px: Float, screenDimPx: Int): Int {
        val safeDim = screenDimPx.coerceAtLeast(1)
        return ((px / safeDim.toFloat()) * NORM_GRID_MAX).toInt().coerceIn(0, NORM_GRID_MAX)
    }

    /**
     * Converts a `0..1000` normalized bounding box into physical screen `Rect`.
     */
    fun norm1000RectToPixels(
        left1000: Int,
        top1000: Int,
        right1000: Int,
        bottom1000: Int,
        screenWidthPx: Int,
        screenHeightPx: Int
    ): Rect {
        val l = norm1000ToPixelX(min(left1000, right1000), screenWidthPx).toInt()
        val r = norm1000ToPixelX(max(left1000, right1000), screenWidthPx).toInt()
        val t = norm1000ToPixelY(min(top1000, bottom1000), screenHeightPx).toInt()
        val b = norm1000ToPixelY(max(top1000, bottom1000), screenHeightPx).toInt()
        return Rect(l, t, max(l + 1, r), max(t + 1, b))
    }

    /**
     * Clean-room `snapRect` IoU geometric snapper:
     * Aligns approximate vision/normalized coordinates onto exact interactive Accessibility bounds.
     * - Stage 1: Highest IoU >= `minIou` (tie-breaking toward smaller specific child controls).
     * - Stage 2: Smallest interactive control containing center point `(cx, cy)` within `marginPx`.
     */
    fun snapRectToBestCandidate(
        predictedRect: Rect,
        candidates: List<BoundsCandidate>,
        minIou: Float = 0.28f,
        marginPx: Int = 18
    ): BoundsCandidate? {
        if (candidates.isEmpty()) return null

        var bestIouCandidate: BoundsCandidate? = null
        var bestIou = 0f
        var bestArea = Int.MAX_VALUE

        for (cand in candidates) {
            val w = cand.rect.width()
            val h = cand.rect.height()
            if (w < 4 || h < 4) continue
            val iou = computeIoU(predictedRect, cand.rect)
            val area = w * h
            if (iou >= minIou) {
                if (iou > bestIou + 0.05f || (iou >= bestIou - 0.05f && area < bestArea)) {
                    bestIou = iou
                    bestArea = area
                    bestIouCandidate = cand
                }
            }
        }
        if (bestIouCandidate != null) return bestIouCandidate

        val cx = predictedRect.centerX()
        val cy = predictedRect.centerY()
        return snapPointToBestCandidate(cx, cy, candidates, marginPx)
    }

    fun snapPointToBestCandidate(
        px: Int,
        py: Int,
        candidates: List<BoundsCandidate>,
        marginPx: Int = 18
    ): BoundsCandidate? {
        var bestContains: BoundsCandidate? = null
        var smallestArea = Int.MAX_VALUE

        for (cand in candidates) {
            val r = cand.rect
            val w = r.width()
            val h = r.height()
            if (w < 4 || h < 4) continue
            val hit = px >= (r.left - marginPx) && px <= (r.right + marginPx) &&
                py >= (r.top - marginPx) && py <= (r.bottom + marginPx)
            if (hit) {
                val area = w * h
                val effectiveArea = if (cand.clickable) area else (area * 2)
                if (effectiveArea < smallestArea) {
                    smallestArea = effectiveArea
                    bestContains = cand
                }
            }
        }
        return bestContains
    }

    fun computeIoU(a: Rect, b: Rect): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interW = interRight - interLeft
        val interH = interBottom - interTop
        if (interW <= 0 || interH <= 0) return 0f
        val interArea = interW.toFloat() * interH.toFloat()
        val areaA = max(1, a.width()).toFloat() * max(1, a.height()).toFloat()
        val areaB = max(1, b.width()).toFloat() * max(1, b.height()).toFloat()
        val union = areaA + areaB - interArea
        return if (union <= 0f) 0f else (interArea / union).coerceIn(0f, 1f)
    }

    /**
     * Folds Devanagari (`\u0900..\u097F`) and Latin/Hinglish text into a unified
     * canonical phonetic consonant skeleton with schwa-deletion resilience.
     */
    fun toConsonantSkeleton(input: String): String {
        if (input.isBlank()) return ""
        val folded = foldDevanagariAndLatin(input)
        if (folded.isEmpty()) return ""

        val out = StringBuilder(folded.length)
        var i = 0
        val n = folded.length
        while (i < n) {
            val c = folded[i]
            val prev = if (i > 0) folded[i - 1] else '\u0000'
            val next = if (i + 1 < n) folded[i + 1] else '\u0000'
            val next2 = if (i + 2 < n) folded[i + 2] else '\u0000'

            // Collapse aspirate & phonetic digraphs (including English soft -dge / vowel+ge -> 'j' as in Message/Page/Bridge!)
            val mapped: Char? = when {
                c == 'd' && next == 'g' && next2 == 'e' -> { i += 2; 'j' }
                c == 'g' && next == 'e' && (i + 2 == n || next2 == 's') && prev in "aeiou" -> { i++; 'j' }
                c == 'p' && next == 'h' -> { i++; 'f' }
                c == 'b' && next == 'h' -> { i++; 'b' }
                c == 't' && next == 'h' -> { i++; 't' }
                c == 'd' && next == 'h' -> { i++; 'd' }
                c == 'k' && next == 'h' -> { i++; 'k' }
                c == 'g' && next == 'h' -> { i++; 'g' }
                c == 'j' && next == 'h' -> { i++; 'j' }
                c == 'c' && next == 'h' -> { i++; 'c' }
                c == 's' && next == 'h' -> { i++; 's' }
                c == 'c' && next == 'k' -> { i++; 'k' }
                c == 'q' && next == 'u' -> { i++; 'k' }
                c == 'c' && (next == 'e' || next == 'i' || next == 'y') -> 's'
                c in "aeiou" -> null
                // Keep 'y' only when acting as a consonant (word-initial or before a vowel), drop trailing '-y' vowel as in "sky"/"skydive"
                c == 'y' -> if (out.isEmpty() || next in "aeiou") 'y' else null
                c == 'h' -> if (out.isEmpty()) 'h' else null
                c == 'w' -> 'v'
                c == 'z' -> 'j'
                c == 'c' || c == 'q' -> 'k'
                c in 'a'..'z' || c in '0'..'9' -> c
                else -> null
            }

            if (mapped != null) {
                if (out.isEmpty() || out[out.length - 1] != mapped) {
                    out.append(mapped)
                }
            }
            i++
        }
        return out.toString()
    }

    private fun foldDevanagariAndLatin(src: String): String {
        val sb = StringBuilder(src.length * 2)
        for (ch in src) {
            when (ch) {
                in 'A'..'Z' -> sb.append(ch + 32)
                in 'a'..'z', in '0'..'9' -> sb.append(ch)
                'x', 'X' -> sb.append("ks")
                // Devanagari independent vowels (keep initial y/v if needed, vowels stripped later)
                '\u0905', '\u0906', '\u0907', '\u0908', '\u0909', '\u090A',
                '\u090F', '\u0910', '\u0913', '\u0914' -> sb.append('a')
                '\u090B' -> sb.append('r')
                // Anusvara / Chandrabindu
                '\u0901', '\u0902' -> sb.append('n')
                // Consonants
                '\u0915', '\u0916', '\u0958', '\u0959' -> sb.append('k') // क ख क़ ख़
                '\u0917', '\u0918', '\u095A' -> sb.append('g')           // ग घ ग़
                '\u0919' -> sb.append('n')                               // ङ
                '\u091A', '\u091B' -> sb.append("ch")                    // च छ
                '\u091C', '\u091D', '\u095B' -> sb.append('j')           // ज झ ज़
                '\u091E' -> sb.append('n')                               // ञ
                '\u091F', '\u0920', '\u0924', '\u0925' -> sb.append('t') // ट ठ त थ
                '\u0921', '\u0922', '\u0926', '\u0927', '\u095C', '\u095D' -> sb.append('d') // ड ढ द ध ड़ ढ़
                '\u0923', '\u0928', '\u0929' -> sb.append('n')           // ण न ऩ
                '\u092A' -> sb.append('p')                               // प
                '\u092B', '\u095E' -> sb.append('f')                     // फ फ़
                '\u092C', '\u092D' -> sb.append('b')                     // ब भ
                '\u092E' -> sb.append('m')                               // म
                '\u092F', '\u095F' -> sb.append('y')                     // य य़
                '\u0930', '\u0931' -> sb.append('r')                     // र ऱ
                '\u0932', '\u0933', '\u0934' -> sb.append('l')           // ल ळ ऴ
                '\u0935' -> sb.append('v')                               // व
                '\u0936', '\u0937', '\u0938' -> sb.append('s')           // श ष स
                '\u0939' -> sb.append('h')                               // ह
                // Devanagari digits ०..९
                in '\u0966'..'\u096F' -> sb.append(('0'.code + (ch.code - 0x0966)).toChar())
                // Vowel matras & halant skipped intentionally (consonant skeleton invariant!)
                in '\u093A'..'\u094F', in '\u0951'..'\u0957', '\u093C' -> Unit
                else -> Unit
            }
        }
        return sb.toString()
    }

    private val UI_SYNONYM_GROUPS: List<Set<String>> = listOf(
        setOf("reel", "reels", "clip", "clips", "clips_tab", "reels_tab", "shorts", "short", "रील", "रील्स"),
        setOf("search", "explore", "find", "search_tab", "खोजें"),
        setOf("home", "feed", "feed_tab", "होम"),
        setOf("profile", "account", "profile_tab", "you"),
        setOf("message", "messages", "direct", "inbox", "dm", "chat", "messenger"),
        setOf("send", "post", "submit", "भेजें"),
        setOf("ok", "okay", "confirm", "got it", "accept", "ठीक है"),
        setOf("like", "heart", "love"),
        setOf("comment", "comments", "reply"),
        setOf("share", "forward"),
        setOf("shutter", "capture", "take photo", "take picture")
    )

    private val NEGATION_PREFIX_RX = Regex("^(?:don't|dont|do not|never|mat|nahi|नहीं|मत)\\b")
    private val LEADING_UI_VERB_RX = Regex("^(?:(?:the|this|that|my|click|tap|press|open|hit|select|go\\s+to)(?:\\s+on)?\\s+)+")
    private val TRAILING_UI_NOUN_RX = Regex("(?:\\s+(?:button|btn|btton|icon|tab|option|menu|bar|page|screen))+$")
    private val RAW_TOKEN_SPLIT_RX = Regex("[^a-z0-9_\\u0900-\\u097f]+")
    private val PART_SPLIT_RX = Regex("[^a-z0-9\\u0900-\\u097f]+")

    private fun stemSingle(token: String): String =
        if (token.length > 3 && token.endsWith("s") && !token.endsWith("ss") &&
            token != "news" && token != "this" && token != "plus"
        ) token.dropLast(1) else token

    private fun stripUiNoiseAndStem(raw: String): String {
        val s = raw.trim().lowercase(java.util.Locale.US)
            .replace(LEADING_UI_VERB_RX, "")
            .replace(TRAILING_UI_NOUN_RX, "")
            .trim()
        return stemSingle(s)
    }

    /**
     * Extracts discriminative tokens and matches query against candidate labels across
     * English, Hindi (Devanagari), and Hinglish. Returns score in `0.0f..1.0f`.
     */
    fun scoreCrossScriptMatch(query: String, candidateLabel: String): Float {
        val qTrim = query.trim()
        val cTrim = candidateLabel.trim()
        if (qTrim.isEmpty() || cTrim.isEmpty()) return 0f

        if (cTrim.equals(qTrim, ignoreCase = true)) return 1.0f
        if (cTrim.contains(qTrim, ignoreCase = true)) return 0.94f

        val qLow = qTrim.lowercase(java.util.Locale.US)
        val cLow = cTrim.lowercase(java.util.Locale.US)
        val isNegated = NEGATION_PREFIX_RX.containsMatchIn(qLow)
        if (!isNegated) {
            val qClean = stripUiNoiseAndStem(qLow)
            val cClean = stripUiNoiseAndStem(cLow)
            if (qClean.isNotEmpty() && cClean.isNotEmpty()) {
                if (qClean == cClean) return 0.97f
                if (qClean.length >= 3 && cClean.contains(qClean)) return 0.93f
                if (cClean.length >= 3 && qClean.contains(cClean) && qClean.split(' ').size <= 3) return 0.93f
                val cTokensRaw = cLow.split(RAW_TOKEN_SPLIT_RX).filter { it.isNotEmpty() }
                val cSubTokens = cLow.split(PART_SPLIT_RX).filter { it.isNotEmpty() }
                for (group in UI_SYNONYM_GROUPS) {
                    val qIn = qClean in group || qLow in group
                    if (!qIn) continue
                    val cIn = cClean in group || cLow in group ||
                        cTokensRaw.any { it in group || stemSingle(it) in group } ||
                        cSubTokens.any { it in group || stemSingle(it) in group }
                    if (cIn) return 0.94f
                }
            }
        } else {
            return 0f
        }

        val qTokens = extractContentSkeletons(qTrim)
        val cTokens = extractContentSkeletons(cTrim)
        val qWhole = toConsonantSkeleton(qTrim)
        val cWhole = toConsonantSkeleton(cTrim)

        if (qWhole.isNotEmpty() && qWhole == cWhole) return 0.96f
        if (qWhole.length >= 3 && cWhole.contains(qWhole)) return 0.88f

        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0f

        var totalBest = 0f
        var exactHits = 0
        for (qt in qTokens) {
            var bestForToken = 0f
            for (ct in cTokens) {
                val s = compareTokenSkeletons(qt, ct)
                if (s > bestForToken) bestForToken = s
            }
            if (bestForToken >= 0.95f) exactHits++
            totalBest += bestForToken
        }

        val avg = totalBest / qTokens.size.toFloat()
        return if (exactHits > 0) max(avg, 0.84f).coerceAtMost(0.95f) else avg
    }

    fun rankCandidates(query: String, candidates: List<Pair<String, String>>, minScore: Float = 0.72f): List<MatchScore> {
        if (query.isBlank() || candidates.isEmpty()) return emptyList()
        val qSkel = toConsonantSkeleton(query)
        val scored = ArrayList<MatchScore>()
        for ((id, label) in candidates) {
            val s = scoreCrossScriptMatch(query, label)
            if (s >= minScore) {
                val exact = qSkel.isNotEmpty() && qSkel == toConsonantSkeleton(label)
                scored.add(MatchScore(id = id, label = label, score = s, exactSkeleton = exact))
            }
        }
        scored.sortWith(compareByDescending<MatchScore> { it.score }.thenBy { it.label.length })
        return scored
    }

    private fun extractContentSkeletons(text: String): List<String> {
        val rawParts = text.split(' ', '\t', '\n', ',', '.', ':', ';', '-', '_', '/', '|', '(', ')')
        val out = ArrayList<String>(rawParts.size)
        for (part in rawParts) {
            val clean = part.trim().lowercase(java.util.Locale.US)
            if (clean.isEmpty() || clean in FILLER_STOPWORDS) continue
            val skel = toConsonantSkeleton(clean)
            if (skel.isNotEmpty()) out.add(skel)
        }
        if (out.isEmpty()) {
            val fallback = toConsonantSkeleton(text)
            if (fallback.isNotEmpty()) out.add(fallback)
        }
        return out
    }

    private fun compareTokenSkeletons(q: String, c: String): Float {
        if (q == c) return 1.0f
        if (q.length >= 3 && (c.startsWith(q) || q.startsWith(c))) return 0.87f
        if (q.length >= 4 && c.contains(q)) return 0.83f
        val maxLen = max(q.length, c.length)
        if (maxLen < 3) return 0f
        val dist = boundedLevenshtein(q, c, maxDist = 2)
        val allowed = if (maxLen <= 5) 1 else 2
        if (dist > allowed) return 0f
        return (1f - dist.toFloat() / maxLen.toFloat()).coerceIn(0f, 0.85f)
    }

    private fun boundedLevenshtein(a: String, b: String, maxDist: Int): Int {
        val n = a.length
        val m = b.length
        if (kotlin.math.abs(n - m) > maxDist) return maxDist + 1
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            var rowMin = curr[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                val v = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                curr[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxDist) return maxDist + 1
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[m]
    }
}
