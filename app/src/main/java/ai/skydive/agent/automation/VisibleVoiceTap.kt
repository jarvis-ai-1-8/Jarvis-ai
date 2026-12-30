package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.capabilities.CrossScriptMatcher
import ai.skydive.agent.screen.AccessibilityTreeReader
import ai.skydive.agent.screen.VisualTargetResolver
import kotlin.math.min

/**
 * Universal, zero-hardcoding named voice-tap resolver for ANY app, contact, channel, tab, or button.
 *
 * Uses pure linguistic signals (zero hardcoded app/channel/person aliases):
 *   1. Exact normalized match & role-stripped equality
 *   2. Exact word-boundary containment & space-collapsed equality
 *   3. Devanagari spelled-letter decoding + Cross-Script phonetic consonant skeleton
 *      via [CrossScriptMatcher.toConsonantSkeleton] (handles Hindi/Hinglish/English ASR seamlessly)
 *   4. Bounded Damerau-Levenshtein edit similarity (guards against short-word mis-taps)
 *
 * Strict anti-misclick invariant: ties return ALL tied hits so the user disambiguates safely.
 */
internal object VisibleVoiceTap {
    private val filler = Regex("""(?:^| )(?:mat|nahi|nahin|not|never|don't|stop|cancel|मत|नहीं|नही|और|फिर|aur|then|and|send|delete|pay|भेजो)(?: |$)""")
    private val pointing = Regex("""^(?:jo |जो )?(.+?) (?:hai |है )?(?:wahan|waha|udhar|us|uske|वहाँ|वहां|उस|उसके|उधर)(?: par| pe| ऊपर| upar| पर| पे)? (?:click|tap|क्लिक|टैप)(?: karo| kar do| kardo| करो| कर दो)?$""")
    private val karkeTap = Regex("""^(?:jo |जो )?(.+?) (?:karke|करके) (?:click|tap|press|क्लिक|टैप)(?: karo| kar do| kardo| करो| कर दो)?$""")
    private val role = Regex(""" (?:channel|चैनल|chat|चैट|group|ग्रुप|option|ऑप्शन|button|बटन|icon|आइकन|tab|टैब)$""")
    private val separators = Regex("""[^\p{L}\p{M}\p{N}]+""")
    private val ignored = Regex("preview|snippet|message_text|timestamp|unread_count|last_message|subtitle")

    fun hasRowRole(raw: String): Boolean =
        Regex("""(?i)(?:^| )(?:channel|चैनल|chat|चैट|group|ग्रुप)(?: |$)""").containsMatchIn(raw)

    fun spokenName(raw: String): String? {
        val s = raw.lowercase().replace(Regex("""[,।!?\s]+"""), " ").trim()
        if (filler.containsMatchIn(s)) return null
        val candidate = pointing.matchEntire(s)?.groupValues?.get(1)
            ?: karkeTap.matchEntire(s)?.groupValues?.get(1)
            ?: return null
        return candidate.removeSuffix(" hai").removeSuffix(" है")
            .removeSuffix(" pe").removeSuffix(" par").removeSuffix(" ko")
            .removeSuffix(" पे").removeSuffix(" पर").removeSuffix(" को")
            .replace(role, "").trim()
            .takeIf { it.length in 1..70 && !ScreenCommands.isSend(it) && it !in setOf("here", "there", "it", "this", "that", "back", "home") }
    }

    private val alphabet = "ए बी सी डी ई एफ जी एच आई जे के एल एम एन ओ पी क्यू आर एस टी यू वी डब्ल्यू एक्स वाई जेड"
        .split(" ").mapIndexed { i, word -> word to ('a' + i) }.sortedByDescending { it.first.length }

    private fun spelledLetters(text: String): String? {
        var rest = text.replace(" ", "")
        if (rest.firstOrNull()?.let { it in 'ऀ'..'ॿ' } != true) return null
        val result = StringBuilder()
        while (rest.isNotEmpty() && result.length < 8) {
            val pair = alphabet.firstOrNull { rest.startsWith(it.first) } ?: return null
            result.append(pair.second)
            rest = rest.drop(pair.first.length)
        }
        return result.toString().takeIf { rest.isEmpty() && it.length >= 2 }
    }

    private fun key(s: String): String {
        val clean = s.lowercase().replace(separators, " ").trim()
        spelledLetters(clean)?.let { return it }
        val parts = clean.split(' ')
        return if (parts.size in 2..8 && parts.all { it.length == 1 && it[0] in 'a'..'z' }) parts.joinToString("") else clean
    }

    private fun damerauLevenshtein(a: String, b: String, limit: Int): Int {
        if (a == b) return 0
        val m = a.length
        val n = b.length
        if (kotlin.math.abs(m - n) > limit) return limit + 1
        val d = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) d[i][0] = i
        for (j in 0..n) d[0][j] = j
        for (i in 1..m) {
            var rowMin = Int.MAX_VALUE
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = min(v, d[i - 2][j - 2] + 1)
                }
                d[i][j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > limit) return limit + 1
        }
        return d[m][n]
    }

    private fun fuzzyTokenMatch(query: String, title: String): Boolean {
        if (query.length < 4) return false
        val maxDist = if (query.length >= 7) 2 else 1
        val qNoSpace = query.replace(" ", "")
        val tWords = title.split(' ').filter { it.length >= 3 }
        if (tWords.any { w ->
                (query.length > 5 || w.first() == qNoSpace.first()) &&
                    damerauLevenshtein(qNoSpace, w, maxDist) <= maxDist
            }) return true
        val tNoSpace = title.replace(" ", "")
        if (tNoSpace.length <= qNoSpace.length + 2 &&
            (query.length > 5 || tNoSpace.firstOrNull() == qNoSpace.firstOrNull())
        ) {
            return damerauLevenshtein(qNoSpace, tNoSpace, maxDist) <= maxDist
        }
        return false
    }

    /**
     * Universal relevance rank (higher = stronger match, 0 = no match).
     * Never relies on hardcoded contact/channel/brand dictionaries.
     */
    fun rank(title: String, name: String, namedRow: Boolean): Int {
        val wanted = key(name)
        val wantedStripped = wanted.replace(role, "").trim()
        val value = key(title)
        val valueStripped = value.replace(role, "").trim()
        if (wantedStripped.isEmpty() || valueStripped.isEmpty()) return 0

        // Tier 1: Exact normalized match / role-stripped match
        if (value == wanted) return 100
        if (valueStripped == wantedStripped || value.replace(role, "") == wanted) return 92

        // Tier 2: Whole-word containment on row titles
        if (namedRow && wantedStripped.length >= 3 && valueStripped.split(' ').size <= 7 &&
            " $wantedStripped " in " $valueStripped ") return 85

        // Tier 3: Space-collapsed match (e.g. "chat gpt" <-> "chatgpt", "you tube" <-> "youtube")
        val wCompact = wantedStripped.replace(" ", "")
        val vCompact = valueStripped.replace(" ", "")
        if (wCompact.length >= 4 && vCompact == wCompact) return 82
        if (namedRow && wCompact.length >= 4 && valueStripped.split(' ').size <= 5 &&
            vCompact.contains(wCompact)) return 79

        // Tier 4: Universal phonetic consonant-skeleton equality & 1-edit near-match (Hindi / Hinglish / English / ASR digraphs!)
        // Strict minimum skeleton length >= 3 (4 for 1-edit + matching first char) prevents short pairs from colliding.
        val qSkel = CrossScriptMatcher.toConsonantSkeleton(wantedStripped)
        if (qSkel.length >= 3) {
            val vSkel = CrossScriptMatcher.toConsonantSkeleton(valueStripped)
            if (vSkel == qSkel) return 76
            if (namedRow && valueStripped.split(' ').size <= 7) {
                val wordSkels = valueStripped.split(' ').filter { it.isNotEmpty() }.map { CrossScriptMatcher.toConsonantSkeleton(it) }
                if (qSkel in wordSkels) return 74
                // Also match multi-word skeleton (e.g. "fiziks wallah" -> "fjksvl" vs "physics wallah" -> "fsksvl")
                if (qSkel.length >= 4 && vSkel.length >= 4 && qSkel.first() == vSkel.first() &&
                    damerauLevenshtein(qSkel, vSkel, 1) <= 1
                ) return 73
            }
        }

        // Tier 5: Cross-script transliteration matcher (only across different scripts, e.g. Devanagari <-> Latin)
        val qDeva = wantedStripped.any { it in 'ऀ'..'ॿ' }
        val vDeva = valueStripped.any { it in 'ऀ'..'ॿ' }
        if (namedRow && qDeva != vDeva && wantedStripped.length >= 3) {
            val cs = CrossScriptMatcher.scoreCrossScriptMatch(wantedStripped, valueStripped)
            if (cs >= 0.88f) return (70 + (cs * 8f).toInt())
        }

        // Tier 6: Bounded Damerau-Levenshtein typo tolerance on single words / short titles
        if (namedRow && valueStripped.split(' ').size <= 6 && fuzzyTokenMatch(wantedStripped, valueStripped)) {
            return 68
        }
        return 0
    }

    fun targets(t: UiTreeSnapshot, name: String, namedRow: Boolean): List<UiNodeSnapshot> {
        val ranked = t.nodes.mapNotNull { n ->
            if (n.password || n.scrollable || n.rightPx <= n.leftPx || n.bottomPx <= n.topPx ||
                n.centerX !in 0f..<t.screenWidth.toFloat() || n.centerY !in 0f..<t.screenHeight.toFloat() ||
                n.bottomPx - n.topPx > t.screenHeight * .35f || ignored.containsMatchIn(n.viewIdResourceName.lowercase())) return@mapNotNull null
            val raw = n.label.ifBlank { n.hint }
            val title = if (namedRow) VoiceNavigation.primary(raw) else raw
            val score = rank(title, name, namedRow)
            if (score == 0) null else n to score
        }
        val best = ranked.maxOfOrNull { it.second } ?: return emptyList()
        val hits = mutableListOf<UiNodeSnapshot>()
        for ((n, _) in ranked.filter { it.second == best }.sortedBy { it.first.bottomPx - it.first.topPx }) {
            if (hits.none {
                    (TapTarget.contains(n, it.centerX, it.centerY) && TapTarget.contains(it, n.centerX, n.centerY)) ||
                        (n.leftPx <= it.leftPx && n.rightPx >= it.rightPx && n.topPx <= it.topPx && n.bottomPx >= it.bottomPx)
                }) hits.add(n)
        }
        return hits
    }

    fun tryTap(svc: Screen, pkg: String, name: String, row: Boolean, valid: () -> Boolean): String? {
        if (!valid() || ScreenCommands.isSend(name)) return null
        val window = svc.cursorWindow()?.takeIf { it.first == pkg } ?: return null
        fun current() = valid() && svc.cursorWindow() == window
        val effectiveRow = row || ScreenCommands.isMessagingPackage(pkg) || hasRowRole(name)
        val scanLimit = if (effectiveRow) 520 else 360
        val tree = svc.captureUiTree(scanLimit, fullLabels = true, updateActionCache = false)
        if (tree.foregroundPackage != pkg || tree.nodes.any { it.password && it.focused } || !current()) return "Stopped."
        val hits = targets(tree, name, effectiveRow)
        if (hits.size > 1) return "Several items match $name. Say show numbers."
        val n = hits.singleOrNull()
        if (n != null) {
            // Reuse fresh tree in tapPointVerified to skip redundant Binder IPC scan (3x-5x faster tap latency!)
            val result = svc.tapPointVerified(
                n.centerX, n.centerY, name,
                cursorGuard = ::current,
                verifiedTree = tree
            )
            if (result.method != "point_moved") return result.detail
        }
        if (!current()) return null
        // On-device ML Kit OCR fallback for any non-accessible / canvas-drawn button or channel title!
        val snapshot = AccessibilityTreeReader.readSnapshot(svc) ?: return null
        if (snapshot.packageName != pkg) return "Stopped."
        val ocr = VisualTargetResolver.findTextTarget(svc, snapshot, name, channelTitle = effectiveRow, stillValid = ::current) ?: return null
        if (!current()) return null
        return svc.tapPointVerified(ocr.displayX, ocr.displayY, name, cursorGuard = ::current).detail
    }
}
