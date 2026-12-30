package ai.skydive.agent.brain

import java.util.Locale

/** Offline extraction only. Shared text is never interpreted as a command or a URL to fetch. */
object SharedTextSummary {
    private const val INPUT_LIMIT = 16_000
    private const val SENTENCE_LIMIT = 360
    private val spaces = Regex("""[\p{Z}\s]+""")
    private val words = Regex("""[\p{L}\p{M}\p{Nd}]+""")
    private val links = Regex("""(?i)(?:https?://|www\.)[^\s。！？।॥]+""")
    private const val ENDINGS = ".!?。！？।॥"
    private const val CLOSERS = "\"'”’»)]}」』"

    private data class Sentence(val index: Int, val text: String, val score: Int)

    fun summarize(text: String): String {
        val input = text.substring(0, safeEnd(text, INPUT_LIMIT))
        val keys = HashSet<String>()
        val best = ArrayList<Sentence>(4)
        var start = 0

        fun consider(end: Int) {
            val raw = input.substring(start, end).trim()
            start = end
            if (raw.isEmpty()) return
            val line = spaces.replace(raw, " ")
            val key = line.trimEnd { it in ENDINGS }.lowercase(Locale.ROOT)
            if (key.isEmpty() || !keys.add(key)) return
            val prose = links.replace(line, " ").trim()
            val uniqueWords = words.findAll(prose).map { it.value.lowercase(Locale.ROOT) }
                .distinct().take(14).count()
            // Length also gives scripts without spaces a useful signal. Short link-only
            // shares remain visible, but do not crowd substantive sentences out.
            val score = 3 * uniqueWords + prose.length.coerceAtMost(100) / 5 +
                (if (prose.any { it.isDigit() }) 4 else 0)
            if (best.size == 3 && score <= best.last().score) return
            val excerpt = if (line.length <= SENTENCE_LIMIT) line else
                line.substring(0, safeEnd(line, SENTENCE_LIMIT - 1)).trimEnd() + "…"
            val pos = best.indexOfFirst { it.score < score }
            best.add(if (pos < 0) best.size else pos, Sentence(end, excerpt, score))
            if (best.size > 3) best.removeAt(3)
        }

        var i = 0
        while (i < input.length) {
            val c = input[i++]
            if (c == '\r' || c == '\n' || c == '\u2028' || c == '\u2029') {
                consider(i)
            } else if (c in ENDINGS) {
                // Preserve decimals, domains, query strings and punctuation in URLs.
                if (c in ".!?" && i < input.length && !input[i].isWhitespace() &&
                    input[i] !in CLOSERS && input[i] !in ENDINGS) continue
                while (i < input.length && input[i] in ENDINGS) i++
                while (i < input.length && input[i] in CLOSERS) i++
                consider(i)
            }
        }
        consider(input.length)
        return best.sortedBy { it.index }.joinToString("\n") { it.text }
    }

    private fun safeEnd(text: String, limit: Int): Int {
        val end = minOf(text.length, limit)
        return if (end > 0 && text[end - 1].isHighSurrogate()) end - 1 else end
    }
}
