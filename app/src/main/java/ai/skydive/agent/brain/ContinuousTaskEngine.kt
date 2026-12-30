package ai.skydive.agent.brain

import java.util.Locale
import java.util.UUID

enum class ContinuationReason {
    MAX_TOKENS,
    TURN_BOUNDARY,
    RECONNECT,
    STREAM_RETRY
}

data class ContinuousTaskSnapshot(
    val taskId: String = "",
    val goal: String = "",
    val active: Boolean = false,
    val paused: Boolean = false,
    val cancelled: Boolean = false,
    val completed: Boolean = false,
    val continuationCount: Int = 0,
    val maxContinuations: Int = ContinuousTaskEngine.DEFAULT_MAX_CONTINUATIONS,
    val deliveredChars: Int = 0,
    val lastTail: String = "",
    val lastReason: String = ""
)

/**
 * Pure-Kotlin detector, marker filter, and overlap trimmer for exhaustive,
 * start-to-finish tasks and explanations (e.g. explaining an entire book without
 * stopping midway or making the user restart).
 */
object ContinuousTaskEngine {
    const val COMPLETION_MARKER = "[TASK_COMPLETE]"
    const val DEFAULT_MAX_CONTINUATIONS = 24
    const val MAX_TAIL_CHARS = 260
    const val MIN_OVERLAP_CHARS = 24

    private val NEGATIVE_BRIEF_PATTERN = Regex(
        """(?i)\b(?:short\s+summary|brief\s+summary|briefly|tldr|tl;dr|one\s+line|1\s+line|two\s+lines?|2\s+lines?|in\s+short|short\s+mein|quick\s+summary)\b|संक्षेप\s+में|दो\s+लाइन|एक\s+लाइन|छोटा\s+सा"""
    )

    private val DO_NOT_STOP_PATTERN = Regex(
        """(?i)\b(?:bina\s+ruk(?:e|ey)?|bin\s+ruk(?:e|ey)?|don['’]?t\s+stop|do\s+not\s+stop|without\s+stop(?:ping)?|never\s+stop|non[\s-]?stop|keep\s+going|keep\s+explaining|keep\s+reading|continuously)\b|बिना\s+रुके|लगातार\s+(?:समझा|एक्सप्लेन|बोल|पढ़)|मत\s+रुकना|रुकना\s+मत"""
    )

    private val STOP_OR_CANCEL_PATTERN = Regex(
        """(?i)(?:^|\s)(?:stop|pause|cancel|halt|quit|exit|shut\s+up|be\s+quiet|enough|ruko|ruk\s+jao|roko|band\s+karo|band\s+kar\s+do|bas\s+karo|chup|ab\s+bas)(?:\s|$)|रुको|रुक\s+जाओ|रोको|बंद\s+करो|बंद\s+कर\s+दो|बस\s+करो|चुप\s+हो\s+जाओ|स्टॉप"""
    )

    private val RESUME_PATTERN = Regex(
        """(?i)^(?:(?:hey|okay|ok|please|ab|अब|हाँ|haan|ha)\s+)*(?:continue|resume|keep\s+going|go\s+on|carry\s+on|next\s+part|next\s+chapter|continue\s+explaining|keep\s+explaining|aage\s+badho|aage\s+batao|aage\s+explain\s+karo|jaari\s+rakho|jari\s+rakho|phir\s+se\s+nahi.*aage|jahan\s+se\s+ruke\s+the.*|आगे\s+बढ़ो|आगे\s+बताओ|आगे\s+समझाओ|जारी\s+रखो|कंटिन्यू)(?:\s+(?:karo|kar\s+do|please|करो|कर\s+दो))?[?.!।]*$"""
    )

    private val START_TO_FINISH_PATTERN = Regex(
        """(?i)\b(?:shuru\s+se\s+(?:leke|lekar|laike)?\s*(?:end|last|aakhir|akhir|ant|aant)\s+tak|start(?:ing)?\s+se\s+(?:end|last)\s+tak|start\s+to\s+(?:finish|end)|beginning\s+to\s+(?:end|finish)|first\s+to\s+last|cover\s+to\s+cover|page\s+by\s+page|chapter\s+by\s+chapter|section\s+by\s+section|from\s+start\s+to\s+(?:finish|end)|from\s+beginning\s+to\s+end|end\s+to\s+end|step\s+by\s+step\s+completely|poora\s+shuru\s+se|pura\s+shuru\s+se)\b|शुरू\s+से\s+(?:लेकर\s+|लेके\s+)?(?:अंत|आंत|आखिर|आखिरी|एंड|लास्ट)\s+तक|अध्याय\s+दर\s+अध्याय|चैप्टर\s+बाय\s+चैप्टर|पेज\s+बाय\s+पेज"""
    )

    private val FULL_WORK_PATTERN = Regex(
        """(?i)\b(?:poori|puri|poora|pura|poore|pure|entire|whole|full|complete)\s+(?:the\s+)?(?:book|kitab|kitaab|pdf|ebook|chapter|story|kahani|novel|guide|course|lecture|article|document|doc|notes|explanation|syllabus)\b|\b(?:book|kitab|kitaab|pdf|ebook|chapter|story|kahani|novel|guide|course|document)\s+(?:ko\s+)?(?:poori|puri|poora|pura|completely|in\s+full|entirely|whole)\b|\b(?:poora|pura|poori|puri)\s+(?:explain|samjhao|samjha\s+do|padho|batao)\b|\b(?:explain|read|teach|cover)\s+(?:it\s+all|everything|the\s+entire|the\s+whole|completely|in\s+full)\b|पूरी\s+(?:किताब|बुक|कहानी|पीडीएफ|गाइड|डॉक्यूमेंट)|पूरा\s+(?:चैप्टर|कोर्स|डॉक्यूमेंट|अध्याय|एक्सप्लेन|समझाओ|पढ़ो)|संपूर्ण\s+(?:किताब|अध्याय|व्याख्या)"""
    )

    private val COMPLETE_MARKER_REGEX = Regex(
        """\[\s*\[?\s*TASK[\s_-]*COMPLETE\s*\]?\s*\]""",
        RegexOption.IGNORE_CASE
    )

    // Strict natural-closing detector for native AUDIO Live mode so the assistant
    // never has to pronounce literal "[TASK_COMPLETE]" brackets aloud.
    private val NATURAL_COMPLETION_REGEX = Regex(
        """(?i)\b(?:that\s+completes\s+(?:the\s+|our\s+|this\s+)?(?:full|entire|whole)\s+(?:book|explanation|guide|course|story|chapter|task|breakdown)|this\s+concludes\s+(?:the\s+|our\s+|this\s+)?(?:full|entire|whole)\s+(?:book|explanation|guide|course|story|task)|we\s+(?:have\s+)?finished\s+(?:the\s+)?(?:entire|whole|full)\s+(?:book|explanation|guide|course|story)|that\s+covers\s+(?:the\s+)?(?:entire|whole)\s+(?:book|guide|course)\s+from\s+(?:start|beginning)\s+to\s+(?:finish|end)|(?:yeh|ye|yahi)\s+(?:thi\s+)?(?:poori|puri)\s+(?:book|kitab|kitaab|explanation|kahani).*(?:khatam|khatm|complete|poori|puri|samapt)|(?:poori|puri)\s+(?:book|kitab|kitaab|explanation|kahani)\s+(?:shuru\s+se\s+(?:end|last|ant|aakhir)\s+tak\s+)?(?:complete|khatam|khatm|poori|puri|samapt)\s+ho\s+gayi)\b|(?:पूरी|संपूर्ण)\s+(?:किताब|बुक|कहानी|गाइड|एक्सप्लेनेशन|व्याख्या).*(?:समाप्त|खत्म|पूर्ण|पूरी\s+हो\s+गई)"""
    )

    fun looksLikeNaturalTaskComplete(text: String): Boolean {
        val clean = text.trim()
        if (clean.length < 18) return false
        return NATURAL_COMPLETION_REGEX.containsMatchIn(clean)
    }

    fun isStopOrCancelRequest(rawText: String): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        val strippedDoNotStop = DO_NOT_STOP_PATTERN.replace(text, " ")
        if (strippedDoNotStop.isBlank()) return false
        return STOP_OR_CANCEL_PATTERN.containsMatchIn(strippedDoNotStop)
    }

    fun isResumeRequest(rawText: String): Boolean {
        val text = rawText.trim()
        if (text.isEmpty() || isStopOrCancelRequest(text)) return false
        return RESUME_PATTERN.matches(text)
    }

    fun isLongTaskRequest(rawText: String): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        if (isStopOrCancelRequest(text)) return false
        if (NEGATIVE_BRIEF_PATTERN.containsMatchIn(text)) return false
        return START_TO_FINISH_PATTERN.containsMatchIn(text) ||
            FULL_WORK_PATTERN.containsMatchIn(text) ||
            DO_NOT_STOP_PATTERN.containsMatchIn(text)
    }

    fun stripCompletionMarker(text: String): Pair<String, Boolean> {
        val found = COMPLETE_MARKER_REGEX.containsMatchIn(text)
        if (!found) return text to false
        val cleaned = COMPLETE_MARKER_REGEX.replace(text, "")
            .replace(Regex("""[ \t]{2,}"""), " ")
            .trimEnd()
        return cleaned to true
    }

    fun extractContinuationTail(text: String, maxChars: Int = MAX_TAIL_CHARS): String {
        val normalized = text.replace(Regex("""\s+"""), " ").trim()
        if (normalized.length <= maxChars) return normalized
        val slice = normalized.takeLast(maxChars)
        val firstSpace = slice.indexOf(' ')
        return if (firstSpace in 1..(maxChars / 3)) slice.substring(firstSpace + 1).trim() else slice.trim()
    }

    /**
     * Removes duplicated leading text when a model repeats the previous ending
     * line while continuing across MAX_TOKENS or reconnect boundaries.
     */
    fun trimLeadingOverlap(
        existingTail: String,
        incoming: String,
        minOverlap: Int = MIN_OVERLAP_CHARS
    ): String {
        val tailNorm = existingTail.trimEnd()
        val incTrim = incoming.trimStart()
        if (tailNorm.length < minOverlap || incTrim.length < minOverlap) return incoming
        val maxCheck = minOf(tailNorm.length, incTrim.length, 220)
        for (len in maxCheck downTo minOverlap) {
            val suffix = tailNorm.substring(tailNorm.length - len)
            val prefix = incTrim.substring(0, len)
            if (suffix.equals(prefix, ignoreCase = true)) {
                return incTrim.substring(len).trimStart(' ', ',', ';', ':', '-', '—', '\n')
            }
        }
        return incoming
    }

    fun buildSystemDirective(goal: String): String {
        val cleanGoal = goal.trim().take(240)
        return """
CONTINUOUS FULL-TASK MODE (ACTIVE):
- User requested a complete start-to-finish task/explanation: "$cleanGoal"
- Do NOT apply the short 1-3 sentence casual limit during this task.
- Cover every section/chapter/part sequentially in clear, natural spoken prose from beginning to end.
- NEVER stop to ask "should I continue?", "want part 2?", or "shall I proceed?". Just keep progressing naturally.
- If a response approaches length limits, end cleanly at a natural point WITHOUT declaring completion — the phone will seamlessly prompt you to continue from the exact next sentence.
- Emit the exact token $COMPLETION_MARKER ONLY once at the very end when the ENTIRE task/book/explanation is genuinely finished from start to end.
        """.trimIndent()
    }

    fun buildContinuationPrompt(
        goal: String,
        reason: ContinuationReason,
        partNumber: Int,
        deliveredChars: Int,
        lastTail: String
    ): String {
        val safeTail = extractContinuationTail(lastTail, 220)
        val reasonNote = when (reason) {
            ContinuationReason.MAX_TOKENS -> "Your previous output hit the length limit mid-way."
            ContinuationReason.TURN_BOUNDARY -> "Proceed immediately with the next section."
            ContinuationReason.RECONNECT -> "The live connection reconnected smoothly."
            ContinuationReason.STREAM_RETRY -> "The previous stream briefly interrupted."
        }
        return buildString {
            appendLine("[AUTO_CONTINUE part=$partNumber deliveredChars=$deliveredChars]")
            appendLine(reasonNote)
            appendLine("Original task: \"${goal.take(200)}\"")
            if (safeTail.isNotEmpty()) {
                appendLine("Exact last spoken text: \"...$safeTail\"")
            }
            appendLine("Continue seamlessly from the VERY NEXT sentence/point right after that text.")
            appendLine("Do NOT restart, do NOT recap earlier parts, do NOT apologize, and do NOT ask 'should I continue?'.")
            append("Only append $COMPLETION_MARKER when the ENTIRE task/explanation is 100% finished from start to end.")
        }
    }

    /**
     * Boundary-safe streaming filter so `[TASK_COMPLETE]` split across two SSE/WS
     * chunks (e.g. `"[TASK_"` + `"COMPLETE]"`) is never spoken aloud or shown.
     */
    class MarkerStreamFilter {
        private val pending = StringBuilder()
        @Volatile var completed: Boolean = false
            private set

        fun reset() {
            pending.clear()
            completed = false
        }

        fun feed(chunk: String): String {
            if (chunk.isEmpty()) return ""
            pending.append(chunk)
            val full = pending.toString()
            val (stripped, found) = stripCompletionMarker(full)
            if (found) {
                completed = true
                pending.clear()
                return stripped
            }
            val holdBack = partialMarkerSuffixLength(stripped)
            if (holdBack > 0) {
                val safe = stripped.substring(0, stripped.length - holdBack)
                pending.clear()
                pending.append(stripped.substring(stripped.length - holdBack))
                return safe
            }
            pending.clear()
            return stripped
        }

        fun flush(): String {
            if (pending.isEmpty()) return ""
            val (stripped, found) = stripCompletionMarker(pending.toString())
            if (found) completed = true
            pending.clear()
            return stripped
        }

        private fun partialMarkerSuffixLength(text: String): Int {
            val targetUpper = COMPLETION_MARKER.uppercase(Locale.US)
            val maxCheck = minOf(text.length, targetUpper.length - 1)
            for (len in maxCheck downTo 1) {
                val suffix = text.substring(text.length - len).uppercase(Locale.US)
                if (targetUpper.startsWith(suffix)) return len
            }
            return 0
        }
    }
}

/**
 * Thread-safe state machine tracking a single long-running task or exhaustive
 * explanation across turn boundaries, MAX_TOKENS continuations, and reconnects.
 */
class ContinuousTaskSession(
    private val defaultMaxContinuations: Int = ContinuousTaskEngine.DEFAULT_MAX_CONTINUATIONS
) {
    private var state = ContinuousTaskSnapshot(maxContinuations = defaultMaxContinuations)
    private val fullTailBuf = StringBuilder()

    @Synchronized
    fun start(goal: String, maxContinuations: Int = defaultMaxContinuations): ContinuousTaskSnapshot {
        fullTailBuf.clear()
        state = ContinuousTaskSnapshot(
            taskId = UUID.randomUUID().toString(),
            goal = goal.trim(),
            active = true,
            paused = false,
            cancelled = false,
            completed = false,
            continuationCount = 0,
            maxContinuations = maxContinuations.coerceIn(1, 60),
            deliveredChars = 0,
            lastTail = "",
            lastReason = "started"
        )
        return state
    }

    @Synchronized
    fun recordEmitted(rawChunk: String): String {
        val (clean0, foundMarker) = ContinuousTaskEngine.stripCompletionMarker(rawChunk)
        if (!state.active) {
            if (foundMarker) state = state.copy(completed = true, active = false)
            return clean0
        }
        val clean = if (state.continuationCount > 0 && state.deliveredChars > 0) {
            ContinuousTaskEngine.trimLeadingOverlap(fullTailBuf.toString(), clean0)
        } else {
            clean0
        }
        if (clean.isNotEmpty()) {
            fullTailBuf.append(clean)
            if (fullTailBuf.length > 600) {
                fullTailBuf.delete(0, fullTailBuf.length - 600)
            }
            state = state.copy(
                deliveredChars = state.deliveredChars + clean.length,
                lastTail = ContinuousTaskEngine.extractContinuationTail(fullTailBuf.toString())
            )
        }
        if (foundMarker) {
            state = state.copy(active = false, paused = false, completed = true, lastReason = "marker_complete")
        }
        return clean
    }

    @Synchronized
    fun shouldAutoContinue(
        finishReason: String?,
        sawCompletionMarker: Boolean,
        truncatedByLimit: Boolean = false
    ): Boolean {
        if (!state.active || state.paused || state.cancelled || state.completed) return false
        if (sawCompletionMarker) return false
        if (state.continuationCount >= state.maxContinuations) return false
        val fr = finishReason?.uppercase(Locale.US).orEmpty()
        if (truncatedByLimit || fr == "MAX_TOKENS" || fr == "LENGTH") return true
        return true
    }

    @Synchronized
    fun consumeContinuation(reason: ContinuationReason): Int? {
        if (!state.active || state.paused || state.cancelled || state.completed) return null
        if (state.continuationCount >= state.maxContinuations) {
            state = state.copy(active = false, paused = true, lastReason = "cap_reached")
            return null
        }
        val next = state.continuationCount + 1
        state = state.copy(continuationCount = next, lastReason = reason.name.lowercase(Locale.US))
        return next
    }

    @Synchronized
    fun buildContinuationPrompt(reason: ContinuationReason): String =
        ContinuousTaskEngine.buildContinuationPrompt(
            goal = state.goal,
            reason = reason,
            partNumber = state.continuationCount.coerceAtLeast(1),
            deliveredChars = state.deliveredChars,
            lastTail = state.lastTail
        )

    @Synchronized
    fun pause(reason: String = "paused"): ContinuousTaskSnapshot {
        if (state.active) {
            state = state.copy(active = false, paused = true, lastReason = reason)
        }
        return state
    }

    @Synchronized
    fun resume(): String? {
        if (!canResume()) return null
        state = state.copy(active = true, paused = false, cancelled = false, lastReason = "resumed")
        return state.goal
    }

    @Synchronized
    fun canResume(): Boolean =
        state.goal.isNotBlank() && state.paused && !state.cancelled && !state.completed &&
            state.continuationCount < state.maxContinuations

    @Synchronized
    fun complete(reason: String = "completed"): ContinuousTaskSnapshot {
        state = state.copy(active = false, paused = false, completed = true, lastReason = reason)
        return state
    }

    @Synchronized
    fun cancel(reason: String = "cancelled"): ContinuousTaskSnapshot {
        fullTailBuf.clear()
        state = state.copy(active = false, paused = false, cancelled = true, completed = false, lastReason = reason)
        return state
    }

    @Synchronized
    fun isActive(): Boolean = state.active && !state.paused && !state.cancelled && !state.completed

    @Synchronized
    fun snapshot(): ContinuousTaskSnapshot = state
}

object ContinuousTaskController {
    private val session = ContinuousTaskSession()

    fun start(goal: String, maxContinuations: Int = ContinuousTaskEngine.DEFAULT_MAX_CONTINUATIONS): ContinuousTaskSnapshot =
        session.start(goal, maxContinuations)

    fun recordEmitted(rawChunk: String): String = session.recordEmitted(rawChunk)

    fun shouldAutoContinue(
        finishReason: String?,
        sawCompletionMarker: Boolean,
        truncatedByLimit: Boolean = false
    ): Boolean = session.shouldAutoContinue(finishReason, sawCompletionMarker, truncatedByLimit)

    fun consumeContinuation(reason: ContinuationReason): Int? = session.consumeContinuation(reason)

    fun buildContinuationPrompt(reason: ContinuationReason): String = session.buildContinuationPrompt(reason)

    fun pause(reason: String = "paused"): ContinuousTaskSnapshot = session.pause(reason)

    fun resume(): String? = session.resume()

    fun canResume(): Boolean = session.canResume()

    fun complete(reason: String = "completed"): ContinuousTaskSnapshot = session.complete(reason)

    fun cancel(reason: String = "cancelled"): ContinuousTaskSnapshot = session.cancel(reason)

    fun isActive(): Boolean = session.isActive()

    fun snapshot(): ContinuousTaskSnapshot = session.snapshot()
}
