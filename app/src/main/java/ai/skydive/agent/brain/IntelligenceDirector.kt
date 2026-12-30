package ai.skydive.agent.brain

import java.util.Locale

/**
 * Adaptive Cognitive Mode selector for Jarvis so every turn gets the exact right
 * blend of speed, reasoning depth, creativity, and executive polish — instead of
 * forcing every prompt through a single low-temperature, 0-thinking stub.
 */
enum class CognitiveMode(
    val wire: String,
    val temperature: Double,
    val thinkingBudget: Int,
    val maxOutputTokens: Int,
    val openAiMaxTokens: Int
) {
    /** Crisp phone controls, toggles, quick status checks — instant zero-latency execution. */
    REFLEX(
        wire = "reflex",
        temperature = 0.25,
        thinkingBudget = 0,
        maxOutputTokens = 512,
        openAiMaxTokens = 400
    ),

    /** Natural human banter, check-ins, emotional support, everyday Q&A — zero thinking lag. */
    CHAT(
        wire = "chat",
        temperature = 0.85,
        thinkingBudget = 0,
        maxOutputTokens = 1024,
        openAiMaxTokens = 900
    ),

    /** Brainstorming, hooks, scripts, stories, poems, design, copy, humor, metaphors, naming. */
    CREATIVE(
        wire = "creative",
        temperature = 0.92,
        thinkingBudget = 1024,
        maxOutputTokens = 2048,
        openAiMaxTokens = 1600
    ),

    /** Strategy, architecture, coding, deep explanations, comparisons, critiques, plans, rewrites. */
    EXECUTIVE(
        wire = "executive",
        temperature = 0.55,
        thinkingBudget = 1024,
        maxOutputTokens = 2048,
        openAiMaxTokens = 1600
    )
}

object IntelligenceDirector {

    private val CREATIVE_PATTERN = Regex(
        """(?i)\b(?:creative|brainstorm|idea|ideas|viral|hook|hooks|script|story|stories|poem|poetry|song|lyrics|caption|captions|slogan|tagline|brand\s+name|title|titles|thumbnail|concept|metaphor|analogy|roast|joke|jokes|funny|witty|twist|pitch|ad\s+copy|copywriting|bio|intro|outro|dialogue|screenplay|scene|storyboard|imagine|invent|reimagine|design|aesthetic|palette|vibe|like\s+a\s+(?:movie|director|poet|child|5|five|rapper|pirate|teacher|scientist|steve\s+jobs|iron\s+man)|in\s+the\s+style\s+of|make\s+it\s+(?:catchy|creative|punchy|funny|cinematic|viral|memorable|bold|emotional))\b|कहानी|कविता|आइडिया|स्क्रिप्ट|हुक|गाना|डायलॉग|मज़ाक|जोक|क्रिएटिव|रचनात्मक|कल्पना|शीर्षक|कैप्शन"""
    )

    private val EXECUTIVE_PATTERN = Regex(
        """(?i)\b(?:strategy|strategic|plan|roadmap|framework|architecture|code|coding|python|kotlin|javascript|typescript|sql|algorithm|debug|refactor|review|critique|audit|analyze|analyse|compare|comparison|trade[\s-]?off|pros\s+and\s+cons|decision|should\s+i|how\s+should|how\s+can\s+i|why\s+should|explain|deep\s+dive|step\s+by\s+step|detailed?|essay|report|proposal|resume|cover\s+letter|email\s+draft|rewrite|improve|polish|professional|executive|summarize|summary|breakdown|teach\s+me|business|marketing|growth|monetize|negotiate|solve|problem)\b|विश्लेषण|योजना|रणनीति|तुलना|समझाओ|विस्तार|सुधारो|प्रोफेशनल|कोड|बिज़नेस|तरीका|सलाह"""
    )

    private val REFLEX_ACTION_PATTERN = Regex(
        """(?i)^(?:open|launch|start|close|tap|click|press|scroll|swipe|type|set|turn\s+on|turn\s+off|mute|unmute|louder|quieter|brighter|darker|go\s+back|go\s+home|take\s+screenshot|lock\s+screen|play|pause|skip|next|previous|battery|volume|brightness|wifi|bluetooth|torch|flashlight)\b|खोलो|बंद\s+करो|चलाओ|रोको|बढ़ाओ|कम\s+करो|बैटरी|वॉल्यूम"""
    )

    private val STYLED_OR_SUBJECTIVE_PATTERN = Regex(
        """(?i)\b(?:like\s+a|as\s+a|in\s+the\s+style\s+of|best|worst|better|should\s+i|how\s+can\s+i|how\s+do\s+i\s+(?:make|build|create|grow|start|write|fix|improve|design)|why\s+(?:should|is\s+it\s+better)|ideas?\s+(?:for|about)|hook\s+(?:for|about)|script\s+(?:for|about)|story\s+(?:about|of)|pitch\s+(?:for|about)|creative|viral|funny|roast|cinematic|analogies?|metaphor|debate|opinion|perspective|critique|improve|rewrite|polish|brainstorm|tagline|slogan|caption|prompt\s+for|strategy|roadmap|plan\s+for)\b|आइडिया|कहानी|स्क्रिप्ट|कैसे\s+बनाएँ|कैसे\s+करें|बेस्ट|सुधारो|रणनीति|विश्लेषण"""
    )

    fun classifyMode(rawText: String, hasActionContext: Boolean = false): CognitiveMode {
        val text = rawText.trim()
        if (text.isEmpty()) return CognitiveMode.CHAT
        val wordCount = text.split(Regex("\\s+")).size
        return when {
            CREATIVE_PATTERN.containsMatchIn(text) -> CognitiveMode.CREATIVE
            EXECUTIVE_PATTERN.containsMatchIn(text) -> CognitiveMode.EXECUTIVE
            hasActionContext && wordCount <= 10 && REFLEX_ACTION_PATTERN.containsMatchIn(text) -> CognitiveMode.REFLEX
            wordCount <= 8 && REFLEX_ACTION_PATTERN.containsMatchIn(text) -> CognitiveMode.REFLEX
            wordCount >= 18 -> CognitiveMode.EXECUTIVE
            else -> CognitiveMode.CHAT
        }
    }

    /**
     * Returns true when a question asks for creativity, opinion, coaching, strategy,
     * humor, or a styled explanation — so BriefingRequest MUST NOT hijack it into a
     * dry 2-sentence Wikipedia intro.
     */
    fun shouldBypassEncyclopedia(rawText: String): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        return STYLED_OR_SUBJECTIVE_PATTERN.containsMatchIn(text) ||
            CREATIVE_PATTERN.containsMatchIn(text)
    }

    /**
     * Returns true when a prompt benefits from live Google Search grounding (current
     * trends, market angles, news, comparisons, prices, dates, or latest releases).
     */
    fun needsLiveGrounding(rawText: String): Boolean {
        val low = rawText.trim().lowercase(Locale.US)
        if (low.isEmpty()) return false
        if (FastRoute.liveFact(rawText) || LiveHeadlines.requested(rawText)) return true
        return Regex(
            """(?i)\b(?:trend|trending|viral\s+right\s+now|latest|newest|current|2025|2026|2027|this\s+year|this\s+week|this\s+month|recent(?:ly)?|update|release|who\s+is\s+currently|stock|price|market|competitors?|news)\b|ट्रेंड|ताज़ा|ताजा|लेटेस्ट|हाल\s+का|अभी|आज"""
        ).containsMatchIn(low)
    }

    /**
     * Token headroom for on-device LiteRT-LM models — fast on reflexes, generous on creative/executive asks.
     */
    fun onDeviceTokenBudget(rawText: String): Int = when (classifyMode(rawText)) {
        CognitiveMode.REFLEX -> 96
        CognitiveMode.CHAT -> 192
        CognitiveMode.CREATIVE, CognitiveMode.EXECUTIVE -> 448
    }

    /**
     * Concise, high-craft directive appended to the system prompt for the active cognitive mode.
     */
    fun craftDirectiveFor(mode: CognitiveMode): String = when (mode) {
        CognitiveMode.REFLEX ->
            "MODE=REFLEX: Execute cleanly and confirm in one crisp, confident line. Zero fluff."
        CognitiveMode.CHAT ->
            "MODE=CHAT: Be genuinely warm, sharp-witted, and human — never sycophantic, never scripted. Read the subtext, match their energy, use one vivid observation when it fits, and skip canned fillers like 'Great question!' or 'How can I help?'. Keep replies punchy (2-4 natural spoken lines) unless depth fits."
        CognitiveMode.CREATIVE ->
            "MODE=CREATIVE: Think like a world-class creative director, storyteller, and viral strategist. Avoid generic clichés and safe textbook answers. Lead with a standout, surprising angle or hook, use vivid sensory language and sharp analogies, and give distinct options with real craft (pacing, emotion, twist, concrete detail) — never vague platitudes. Match spoken cadence across clean SAY lines without markdown clutter, and offer one smart next creative lever."
        CognitiveMode.EXECUTIVE ->
            "MODE=EXECUTIVE: Think like a principal engineer, McKinsey-level strategist, and senior editor rolled into one. Be incisive, structured, and opinionated with clear trade-offs. Lead immediately with the sharpest answer or recommendation, back it with concrete specifics/examples/numbers, cut every ounce of throat-clearing filler, and finish with the single highest-leverage next step. When delivering spoken replies, break key insights cleanly across sequential SAY lines."
    }
}
