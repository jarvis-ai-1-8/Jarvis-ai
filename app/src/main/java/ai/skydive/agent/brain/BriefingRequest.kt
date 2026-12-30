package ai.skydive.agent.brain

import kotlinx.serialization.Serializable

/** Depth and tone are independent. "Short and gentle" should never turn into a long lesson. */
data class BriefingRequest(
    val subject: String,
    val question: String,
    val depth: String,
    val tone: String,
    val shape: String,
    val language: String,
    val current: Boolean,
    val needsSearch: Boolean
) {
    val explicitCards get() = wantsCards(question)
    val explicitVisual get() = wantsImage(question)
    val headlines get() = LiveHeadlines.requested(question)
    val count get() = when (depth) { "one" -> 1; "short" -> 2; "deep" -> 6; else -> 3 }
    val comparison: List<String> get() {
        if (shape != "compare" || current) return emptyList()
        return subject.split(Regex("""(?i)\s+(?:vs\.?|versus|and|with|और)\s+"""))
            .map { it.trim() }.takeIf { it.size == 2 && it.all { s -> s.length in 2..50 } }.orEmpty()
    }
    val canUseArticle get() = !current && subject.split(" ").size <= 10 &&
        (!needsSearch || comparison.isNotEmpty() || Regex("""(?i)^how (?:does|do) .{2,80} work[?.! ]*$""").matches(question))
    val hindi get() = language == "hi"
    val cacheKey get() = listOf(language, subject.lowercase(), question.lowercase(), depth, tone, shape).joinToString("|")
    val direction get() = when (tone) {
        "warm" -> "Use a calm friendly voice and a familiar concrete example. Avoid jargon, diagnoses and pet names."
        "technical" -> "Be precise. Name the mechanism, define terms and distinguish evidence from inference."
        else -> "Be conversational and specific. Begin with a direct answer."
    }

    companion object {
        private val cards = Regex("""(?i)\b(?:(?:in |as |using |with )?(?:a )?(?:flash[ -]?)?cards?[- ](?:style|format|mode)|(?:in|as|using|with) (?:a |the )?(?:flash[ -]?)?cards?|flashcards?)\b(?: (?:me|mein|में))?|(?:कार्ड्स?|कार्ड|cards?) (?:स्टाइल |फॉर्मेट |style |format )?(?:में|mein\b|me\b)""")
        private val noCards = Regex("""(?i)\b(?:no|not|without|don't use|do not use) (?:(?:in|as|using) )?(?:a )?(?:flash[ -]?)?cards?(?:[- ](?:style|format|mode))?\b|(?:cards?|कार्ड्स|कार्ड)(?: (?:style|format|स्टाइल|फॉर्मेट))?(?: (?:mein|me|में))? (?:nahi[n]?|mat|नहीं|मत)(?: (?:dikhao|banao|दिखाओ|बनाओ))?""")
        private val visual = Regex("""(?i)\b(?:visually|visual explanation|with visuals|with (?:a |an )?(?:diagrams?|pictures?|images?|illustrations?)|visualize|visualise|visual (?=explain\b|samjhao\b|dikhao\b|समझाओ|दिखाओ)|(?:in )?visual (?:style|format|mode)(?: mein| me| में)?)\b|(?:चित्र|तस्वीर|डायग्राम|फोटो|इमेज) के साथ|दृश्य रूप से|विज़?ुअल(?:ली|ी)?(?: (?:स्टाइल|फॉर्मेट) में)?|(?:image|picture|diagram|photo) ke saath\b""")
        private val noVisual = Regex("""(?i)\b(?:not visually|without (?:any )?(?:visuals?|pictures?|images?|diagrams?)|no visuals?)\b|(?:visually|विज़?ुअल(?:ली|ी)?) (?:नहीं|मत|nahi[n]?|mat)\b""")
        fun wantsCards(text: String) = cards.containsMatchIn(text.replace(noCards, ""))
        fun wantsImage(text: String) = !wantsCards(text) && visual.containsMatchIn(text.replace(noVisual, ""))
        private val speechEnd = Regex("""(?i)\s+(?:ko |को )?(?:explain (?:kar do|karo|कर दो|करो)|samjha do|samjhao|samjhaao|dikhao|दिखाओ|समझा दो|समझाओ|एक्सप्लेन करो|एक्सप्लेन कर दो)$""")
        private val followStyle = Regex("""(?i)^(?:isko|ise|yeh|usko|use|इसे|इसको|उसको|उसे|यही|ये|वही|it|that)?\s*(?:explain karo|explain कर दो|samjhao|dikhao|समझाओ|दिखाओ|समझा दो)?$""")
        private val personal = Regex("""(?i)\b(?:my|your|our|me on|password|passcode|otp|pin code|address book|messages?|contacts?|clipboard|screen|settings|location|battery|email|inbox|api[ _-]?key|key token|secret|token|bank account|wifi password|private|phone number|mera|meri|mere|tumhara)\b|मेरी|मेरे|मेरा|पासवर्ड|स्क्रीन|@|https?://|(?:\d[\s()-]*){7}""")
        private val quick = Regex("""(?i)\b(?:short|brief(?:ly)?|quick(?:ly)?|tldr|tl;dr|concise|two lines?|2 lines?|short mein|jaldi|chhota|two sentences?)\b|छोटा|संक्षेप|जल्दी|दो लाइन|दो वाक्य|थोरैमा""")
        private val single = Regex("""(?i)(?:one|1|ek)\s+(?:line|sentence)|एक (?:लाइन|वाक्य)""")
        private val deep = Regex("""(?i)\b(?:long|detailed|details?|deep(?:ly)?|in depth|everything|step by step|step-by-step|thoroughly|elaborate|vistaar|vistar)\b|विस्तार|पूरी जानकारी|गहराई|विस्तृत|डिटेल""")
        private val warm = Regex("""(?i)\b(?:confused|overwhelmed|sweet(?:ly)?|gentle|like (?:i'm|i am) (?:5|five)|eli5|gently|simple|simply|kid|child|beginner|easy|simpler|friendly|pyaar|pyar|aasaan|aasan|samajh nahi)\b|प्यार|समझ नहीं|आसान|सरल|बच्चे|बिस्तारै""")
        private val expert = Regex("""(?i)\b(?:technical(?:ly)?|expert|scientific(?:ally)?|ai[- ](?:style|type)|engineer|advanced)\b|तकनीकी|वैज्ञानिक""")
        private val fresh = Regex("""(?i)\b(?:now|right now|today|current(?:ly)?|latest|news|real[- ]?time|live|this (?:year|week|month)|recent|weather|price|net worth|score|ceo of|president of|prime minister of|google|search the web)\b|अभी|आज|ताज़ा|ताजा|लेटेस्ट|हाल का|खबर""")
        private val preface = Regex("""(?i)^(?:(?:hey |okay )?(?:jarvis(?:[ -]?ai)?)|please|can you|could you|would you|just|quickly|briefly|simply|gently|in (?:short and sweet|short|detail|brief|simple terms)|short and sweet|eli5|i(?:'m| am) (?:confused|overwhelmed)|ach+a+|ac+ha+|are+y?|arre+|suno+|sunno+|sun|listen|well|so+|ok(?:ay)?|hmm+|hm+|uh+|um+|oh+|toh?|ya+r+|bhai+|bro|dude|actually|basically|matlab|dekho|suniye|अच्छा|अरे|सुनो|सुनिए|यार|भाई|तो|मतलब|हाँ|हां|मुझे|please tell me)[\s,.:!।–-]+""")
        private val end = Regex("""(?i)(?:\s*[,?!.।–-]?\s+)(?:in (?:one|two|1|2) (?:lines?|sentences?)|(?:in )?(?:short and sweet|short|brief|detail|depth|simple (?:words|terms|language)|technical (?:terms|detail|language|style)|(?:a |an )?(?:sweet|simple|friendly|gentle|ai[- ]type|ai) (?:style|way))|technical(?:ly)?|quickly|briefly|gently|sweetly|simply|like (?:i'm|i am) (?:5|five)|for beginners|please|step by step|(?:short|detail|pyar|pyaar|aasan shabdon) (?:me|mein|se)|संक्षेप में|प्यार से|विस्तार से|दो लाइन में|आसान भाषा में|जल्दी)(?:\s+(?:please|samjhao|batao|बताओ|समझाओ))?[?.!।]*$""")
        private val other = Regex("""(?i)^(?:how (?:does|do|did|is|are)|why (?:does|is|are|do|did)|compare|what makes|what happened to|latest (?:news|updates?) (?:about|on)|how much is|what's|who's)\s+(.+)$""")
        private val hinglish = Regex("""(?i)^(.+?)\s+(?:kaun (?:hai|tha|the|hain)|kya hai|ke (?:baare|bare) (?:me|mein)(?: .*)?|को हुन्|के हो|के बारे में(?: .*)?|कौन (?:था|थे|है|हैं)|क्या है|बताओ|समझाओ|samjhao|batao)$""")
        private val process = Regex("""(?i)^(?:why|how|compare|what makes|what happened)|\bvs\.?\b|कैसे|क्यों|तुलना""")
        private val unsafeTopic = Regex("""(?i)^(?:you|i|me|we|it|that|this|his|her|their|him|them|us|here|there|on my|a secret|going on|doing|can i|can you|to |kya |tum |aap )(\b|$)|^इस|^उस|^उन""")

        fun parse(raw: String, topicHint: String = "", styleHint: String = "", depthHint: String = "", last: String = ""): BriefingRequest? {
            val input = raw.trim().replace(Regex("""\s+"""), " ")
            if (input.isBlank() || input.length > 350 || personal.containsMatchIn(input) ||
                RichExplanationHub.isScreenVisualExplanationQuery(input)) return null
            // Never hijack creative, opinion, strategy, or styled-explanation prompts into dry Wikipedia snippets!
            if (IntelligenceDirector.shouldBypassEncyclopedia(input) && !wantsCards(input) && !wantsImage(input) && !LiveHeadlines.requested(input) && !FastRoute.liveFact(input)) return null
            var clean = input.trimEnd('?', '.', '!', '।', ' ')
            clean = clean.replace(noCards, "").replace(noVisual, "").replace(cards, "").replace(Regex("""\s+"""), " ").trim(' ', ',', '.', '-')
            clean = clean.replace(Regex("""(?i)^visually (?:explain|describe|teach) """), "explain ")
            repeat(4) { clean = clean.replace(preface, "").replace(end, "").trim() }
            if (visual.containsMatchIn(clean)) {
                clean = clean.replace(Regex("""(?i)^(?:give me |show me |make |create )?(?:a |an )?visual explanation (?:of|for|about) """), "explain ")
                    .replace(Regex("""(?i)^(?:visualize|visualise) """), "explain ")
                    .replace(visual, "").replace(Regex("""\s+"""), " ").trim()
                    .replace(Regex("""(?i)^explain (how |why |what |who |compare )"""), "$1")
                repeat(2) { clean = clean.replace(end, "").trim() }
                clean = clean.replace(Regex("""(?i)^explain\s*[:,-]\s*"""), "explain ")
                if (clean.lowercase() in setOf("show me", "give me", "make", "create")) return null
            }
            if (wantsImage(input) || wantsCards(input)) {
                clean = clean.trim(' ', ',', '-', '।').replace(Regex("""(?i)^(?:mujhe|mujhey|ab|अब|मुझे)\s+"""), "")
                    .replace(speechEnd, "").trim(' ', ',', '-', '।')
                    .replace(Regex("""(?i)^(?:teach|describe|show me|show)\s+"""), "explain ")
            }
            if ((wantsImage(input) || wantsCards(input)) &&
                (clean.lowercase() in setOf("", "explain", "show it", "show that") || followStyle.matches(clean))) {
                if (last.isBlank()) return null
                clean = "explain it"
            }
            val follow = last.isNotBlank() && Regex("""(?i)^(?:tell me more|more|more detail|explain (?:it|that|again)|go deeper|make it (?:shorter|simpler)|shorter|simpler|और बताओ|फिर समझाओ|aur batao|samajh nahi aaya|समझ नहीं आया)$""").matches(clean)
            val special = other.matchEntire(clean)?.groupValues?.get(1)
            val pair = Regex("""(?i)^(.{2,45})\s+(?:vs\.?|versus)\s+(.{2,45})$""").matches(clean)
            val extracted = if (LiveHeadlines.requested(input) || FastRoute.liveFact(input)) clean else hinglish.matchEntire(clean)?.groupValues?.get(1)
                ?: RichExplanationHub.extractTopic(clean) ?: special ?: clean.takeIf { pair || wantsCards(input) || wantsImage(input) }
            val subject = ParallelKnowledgeMatrix.cleanVoiceSubject(
                if (follow) last else topicHint.ifBlank { extracted.orEmpty() }
            )
                .replace(Regex("""(?i)^(?:a|an|the|about)\s+"""), "")
                .replace(Regex("""(?i)\s+(?:work|works|function|happen)$"""), "")
                .trim(' ', '?', '!', '.', ',', '।')
            if (subject.length !in 2..105 || personal.containsMatchIn(subject) ||
                subject.lowercase() in setOf("time","date","status","wifi","he","she","they","your name") ||
                unsafeTopic.containsMatchIn(subject) || subject.none { it.isLetter() }) return null
            val depth = when {
                single.containsMatchIn(input) -> "one"
                quick.containsMatchIn(input) || clean.equals("shorter",true) -> "short"
                deep.containsMatchIn(input) || (follow && Regex("""(?i)more|deeper|और बताओ|aur batao""").containsMatchIn(clean)) -> "deep"
                depthHint in setOf("short","one","deep") -> depthHint
                else -> "normal"
            }
            val tone = when {
                warm.containsMatchIn(input) -> "warm"
                expert.containsMatchIn(input) -> "technical"
                styleHint in setOf("warm","technical") -> styleHint
                else -> "natural"
            }
            val shape = when {
                Regex("""(?i)\b(?:compare|vs|versus)\b|तुलना""").containsMatchIn(input) -> "compare"
                depth == "one" || depth == "short" -> "brief"
                process.containsMatchIn(clean) || tone == "technical" -> "steps"
                Regex("""(?i)^(?:who|biography|history)|कौन|kaun|को हुन्""").containsMatchIn(clean) -> "timeline"
                else -> "discover"
            }
            val language = when {
                input.contains("नेपाली") || input.contains("को हुन्") || input.contains("के हो") -> "ne"
                RichExplanationHub.containsDevanagari(input) || Regex("""(?i)\b(?:kaun|kya|samjhao|batao|mein|hindi|hinglish)\b""").containsMatchIn(input) -> "hi"
                else -> "en"
            }
            val current = fresh.containsMatchIn(input) || LiveHeadlines.requested(input) || FastRoute.liveFact(input)
            return BriefingRequest(subject, input, depth, tone, shape, language, current,
                current || (special != null && !clean.startsWith("who's",true) && !clean.startsWith("what's",true)) || process.containsMatchIn(clean) || clean.startsWith("how many",true) ||
                    Regex("""(?i)\b(?:versus|vs|difference between|capital of|population of|founder of|history of the|age of)\b""").containsMatchIn(clean))
        }
    }
}

@Serializable
data class BriefSource(val title: String, val url: String)

@Serializable
data class BriefSide(val title: String, val image: String, val fact: String)

@Serializable
data class BriefMetric(val label:String,val value:Double,val unit:String)

@Serializable
data class VisualBrief(
    val id: String, val title: String, val shape: String, val tone: String, val depth: String,
    val language: String, val lines: List<String> = emptyList(), val subtitle: String = "",
    val image: String = "", val sources: List<BriefSource> = emptyList(),
    val sides: List<BriefSide> = emptyList(),
    val provider: String = "", val suggestions: String = "", val cached: Boolean = false,
    val more: List<String> = emptyList(), val pending: Boolean = false,
    val progress: Int = 100, val stage: String = "", val started: Long = System.currentTimeMillis(),
    val example: String = "", val failed: Boolean = false,
    val heroMetric:String="", val series:List<BriefMetric> = emptyList(),
    val stamp: Long = System.currentTimeMillis()
) {
    val presentable get() = failed || (!pending && progress >= 100)
    val speech get() = lines.joinToString(" ")
    fun dossier() = ai.skydive.agent.overlay.HoloDossier(
        id = id, title = title, subtitle = subtitle, summary = speech, sourceUrl = sources.firstOrNull()?.url.orEmpty(),
        beats = lines.map { ai.skydive.agent.overlay.HoloBeat(it) }, brief = this
    )
}
