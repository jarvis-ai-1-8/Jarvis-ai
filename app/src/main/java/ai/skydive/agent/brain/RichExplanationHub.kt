package ai.skydive.agent.brain

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class RichMediaImage(
    val url: String,
    val caption: String
)

data class RichExplanationCard(
    val title: String,
    val subtitle: String,
    val summary: String,
    val highlights: List<String>,
    val images: List<RichMediaImage>,
    val sourceUrl: String,
    val spokenSummary: String,
    val stats: List<Pair<String, String>> = emptyList(),
    val sectionLabel: String = ""
)

/**
 * Free ($0, Zero API Key) Practical Knowledge & Real-Photo Visual Card Engine.
 *
 * For deep questions like "Who is Elon Musk?", "Explain black holes", or "एलोन मस्क कौन है":
 *   1. Resolves the exact Wikipedia topic (English or Hindi automatically)
 *   2. Fetches verified summary facts + real practical high-res photos from Wikimedia
 *   3. Produces a warm, humanized, scannable visual card directly inside Skydive Chat
 *   4. Works even without any cloud API key or when a cloud quota hits 429!
 */
object RichExplanationHub {
    internal suspend fun fetchOgImageFromUrls(urls:List<String>):String? =
        SourceIllustration.fetchOgImageFromUrls(urls)


    private const val USER_AGENT = "JARVIS-AI/4.7 (Android; Personal Assistant)"
    private const val CONNECT_TIMEOUT_MS = 3000
    private const val READ_TIMEOUT_MS = 4500
    private const val MAX_IMAGES = 4

    private val json = Json { ignoreUnknownKeys = true }

    // 12 MB in-memory LRU cache for instant smooth chat photo scrolling
    private val bitmapCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    // Small in-memory full-article cache so follow-ups ("his childhood", "career", "family")
    // slice the exact Wikipedia section in <20 ms with zero extra network wait!
    private val extractCache = LinkedHashMap<String, String>(6, 0.75f, true)

    @Volatile
    var lastTopicTitle: String = ""
        private set

    @Volatile
    var lastTopicLang: String = "en"
        private set

    @Volatile
    var lastHeroImages: List<RichMediaImage> = emptyList()
        private set

    @Volatile
    var lastSourceUrl: String = ""
        private set

    private val ASPECT_KEYWORDS: List<Pair<List<String>, List<String>>> = listOf(
        listOf("childhood", "early life", "young", "kid", "growing up", "birthplace", "बचपन", "शुरुआती जीवन") to
            listOf("Early life and education", "Early life", "Childhood", "Background", "प्रारंभिक जीवन", "बचपन"),
        listOf("education", "school", "college", "university", "degree", "study", "studied", "शिक्षा", "पढ़ाई") to
            listOf("Education", "Early life and education", "Academic", "शिक्षा"),
        listOf("career", "work", "history", "journey", "business", "companies", "company", "करियर", "कंपनी") to
            listOf("Business career", "Career", "Companies", "Work", "करियर"),
        listOf("family", "parents", "father", "mother", "wife", "children", "kids", "personal life", "married", "परिवार", "शादी") to
            listOf("Personal life", "Family", "Relationships", "निजी जीवन", "परिवार"),
        listOf("net worth", "wealth", "rich", "money", "fortune", "billion", "संपत्ति") to
            listOf("Wealth", "Net worth", "Financial", "Business career"),
        listOf("spacex", "rocket", "starship", "falcon", "mars", "starlink") to
            listOf("SpaceX", "Starlink"),
        listOf("tesla", "ev", "car", "electric vehicle") to
            listOf("Tesla", "Tesla, Inc."),
        listOf("neuralink", "brain", "chip") to listOf("Neuralink"),
        listOf("paypal", "x.com", "zip2") to listOf("X.com and PayPal", "Zip2"),
        listOf("awards", "honors", "achievements", "prize", "पुरस्कार") to
            listOf("Awards", "Honors", "Recognition", "Achievements")
    )

    private val PRONOUN_MARKERS = listOf(
        "his ", "her ", "their ", "him ", "its ", "about his", "about her", "about their",
        "uske ", "uska ", "uski ", "unka ", "unki ", "unke ", "उसके ", "उनके ", "उनकी ", "उसका "
    )

    internal fun rememberBrief(brief: VisualBrief) {
        lastTopicTitle = brief.title
        lastSourceUrl = brief.sources.firstOrNull { it.url.contains(".wikipedia.org/") }?.url.orEmpty()
        lastTopicLang = lastSourceUrl.substringAfter("https://").substringBefore('.').ifBlank { brief.language }
        lastHeroImages = listOfNotNull(brief.image.takeIf(String::isNotBlank)?.let { RichMediaImage(it,brief.title) })
    }

    fun clearContext() {
        VisualKnowledge.clear()
        lastTopicTitle = ""
        lastTopicLang = "en"
        lastHeroImages = emptyList()
        lastSourceUrl = ""
    }

    /**
     * Detects follow-up aspect queries referring to the previously briefed subject
     * (e.g. "explain about their childhood detail", "tell me about his companies").
     * Returns `(displayLabel, sectionHeadingCandidates)`.
     */
    fun extractFollowUpAspect(rawQuery: String): Pair<String, List<String>>? {
        if (lastTopicTitle.isBlank()) return null
        val low = rawQuery.trim().lowercase(Locale.US)
        val hasPronoun = PRONOUN_MARKERS.any { low.contains(it) }
        val shortAspectOnly = low.split(Regex("\\s+")).size <= 7
        for ((triggers, headings) in ASPECT_KEYWORDS) {
            val matched = triggers.firstOrNull { low.contains(it) }
            if (matched != null && (hasPronoun || shortAspectOnly || !low.contains(lastTopicTitle.lowercase(Locale.US)))) {
                // Make sure user isn't asking about a brand-new named entity like "Bill Gates childhood"
                val withoutNoise = low
                    .replace(Regex("""\b(explain|tell|me|about|detail|details|more|his|her|their|him|its|the|please|now|in|show|give|us|and|of|on|for|what|was|is|were)\b"""), " ")
                    .replace(matched, " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                if (withoutNoise.isEmpty() || lastTopicTitle.lowercase(Locale.US).contains(withoutNoise)) {
                    val label = headings.first().replaceFirstChar { it.uppercase() }
                    return label to headings
                }
            }
        }
        return null
    }

    private val DEEP_ENTITY_TRIGGERS = listOf(
        Regex("""^(?:who\s+is|who\s+was|who\s+are)\s+(.+?)[.?!।]*$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:tell\s+me\s+(?:everything\s+)?about|explain(?:\s+to\s+me|\s+me)?(?:\s+about)?|show\s+me(?:\s+about)?|history\s+of|biography\s+of|guide\s+to|teach\s+me\s+about|describe)\s+(.+?)[.?!।]*$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:how\s+many\s+.+?\s+(?:in|does|do|has|have)\s+(?:a\s+|an\s+|the\s+)?)(.+?)[.?!।]*$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:what\s+is|what\s+are|what\s+was)\s+(?:a\s+|an\s+|the\s+)?(.+?)[.?!।]*$""", RegexOption.IGNORE_CASE),
        Regex("""^(.+?)\s+(?:के\s+बारे\s+में\s+बताओ|कौन\s+है|कौन\s+थे|क्या\s+है|समझाओ|कितने\s+होते\s+हैं)[.?!।]*$""")
    )

    private val SKIP_TOPIC_TOKENS = setOf(
        "this", "that", "here", "it", "my screen", "on my screen", "the time",
        "time", "date", "battery", "wifi", "status", "your name", "you",
        "this image", "this photo", "my display",
        "him", "her", "them", "he", "she", "they", "us", "me", "himself", "herself",
        "themselves", "someone", "somebody", "anyone", "this guy", "that guy",
        "this person", "that person", "more", "that one", "this one",
        "यह", "वह", "उसे", "उन्हें", "उनके", "इसके", "उसका", "उसकी"
    )

    /**
     * Detects when the user is asking Jarvis to visually explain what is currently
     * displayed on the phone screen (e.g. "explain this image on my display",
     * "highlight the teeth in this photo", "what is on my screen").
     */
    fun isScreenVisualExplanationQuery(query: String): Boolean {
        val low = query.trim().lowercase(Locale.US)
        val mentionsDisplay = listOf(
            "my screen", "on screen", "on display", "my display",
            "this image", "this photo", "this picture", "this chart",
            "shown here", "looking at", "highlight the", "point out",
            "screen par", "display par"
        ).any { low.contains(it) } || Regex("""\bis\s+(?:photo|image)\b""").containsMatchIn(low)
        if (!mentionsDisplay) return false
        return listOf(
            "explain", "what", "how many", "which", "show", "tell", "point",
            "highlight", "label", "identify", "analyze", "describe", "teeth",
            "part", "समझाओ", "बताओ", "दिखाओ", "कौन"
        ).any { low.contains(it) }
    }

    fun isDeepKnowledgeQuestion(query: String): Boolean {
        if (isScreenVisualExplanationQuery(query)) return false
        if (extractFollowUpAspect(query) != null) return true
        val topic = extractTopic(query) ?: return false
        val low = topic.lowercase(Locale.US).trim()
        if (low in SKIP_TOPIC_TOKENS || topic.length < 2) {
            // Allow "explain about him" ONLY if we actually have a verified prior topic
            return low in setOf("him", "her", "them", "it", "उसे", "उन्हें") && lastTopicTitle.isNotBlank()
        }
        if (query.lowercase(Locale.US).contains("screen") || query.lowercase(Locale.US).contains("battery")) {
            return false
        }
        return true
    }

    fun extractTopic(rawQuery: String): String? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return null
        var candidate: String? = null
        for (rx in DEEP_ENTITY_TRIGGERS) {
            val m = rx.matchEntire(trimmed)
            if (m != null) {
                candidate = m.groupValues.getOrNull(1)?.trim()
                break
            }
        }
        if (candidate.isNullOrBlank()) return null

        // Strip trailing filler phrases ("in detail", "with images", "practical", "विस्तार से")
        val cleaned = candidate
            .replace(Regex("""\s+(?:in\s+detail|with\s+(?:practical\s+)?(?:images|photos|examples|pictures)|step\s+by\s+step|simply|like\s+a\s+human|for\s+beginners|विस्तार\s+से|फोटो\s+के\s+साथ).*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .trimEnd('.', '?', '!', '।', ',', ';')
        return cleaned.takeIf { it.length >= 2 }
    }

    fun containsDevanagari(text: String): Boolean =
        text.any { it in '\u0900'..'\u097F' }

    /**
     * Fetches a verified encyclopedic summary + up to 4 real practical photos from Wikipedia.
     * Fixes duplicate searchBestTitle() HTTP calls.
     */
    fun fetchExplanationCard(rawQuery: String, preferHindi: Boolean = false): RichExplanationCard? =
        fetchExplanationCardInternal(rawQuery, preferHindi, includeMediaList = true)

    /**
     * Ultra-fast path (~350ms): 1 search call + 1 summary call (NO blocking media-list!)
     * so the transparent Glass HUD opens and begins speaking immediately; call
     * [fetchExtraPhotos] asynchronously to enrich the photo gallery in place.
     */
    fun fetchSummaryCardFast(rawQuery: String, preferHindi: Boolean = false): RichExplanationCard? =
        fetchExplanationCardInternal(rawQuery, preferHindi, includeMediaList = false)

    private fun fetchExplanationCardInternal(
        rawQuery: String,
        preferHindi: Boolean,
        includeMediaList: Boolean
    ): RichExplanationCard? {
        val rawTopic = extractTopic(rawQuery) ?: return null
        val topic = if (rawTopic.lowercase(Locale.US) in SKIP_TOPIC_TOKENS) {
            lastTopicTitle.takeIf { it.isNotBlank() } ?: return null
        } else {
            rawTopic
        }
        // Always match Wikipedia language strictly to the QUERY script (never pull Hindi/Urdu for English queries!)
        val lang = if (containsDevanagari(topic) || (preferHindi && containsDevanagari(rawQuery))) "hi" else "en"
        val (activeLang, finalTitle) = resolveBestLangAndTitle(topic, lang) ?: return null

        val encodedTitle = URLEncoder.encode(finalTitle.replace(' ', '_'), StandardCharsets.UTF_8.name())
            .replace("+", "%20")

        val summaryBody = httpGet("https://$activeLang.wikipedia.org/api/rest_v1/page/summary/$encodedTitle") ?: return null
        val summaryObj = runCatching { json.parseToJsonElement(summaryBody).jsonObject }.getOrNull() ?: return null

        val displayTitle = summaryObj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { finalTitle }
        val description = summaryObj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawExtract = summaryObj["extract"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawExtract.isBlank()) return null

        val sourceUrl = summaryObj["content_urls"]?.jsonObject
            ?.get("desktop")?.jsonObject
            ?.get("page")?.jsonPrimitive?.contentOrNull.orEmpty()

        val images = ArrayList<RichMediaImage>()
        val thumbUrl = summaryObj["thumbnail"]?.jsonObject?.get("source")?.jsonPrimitive?.contentOrNull
        if (!thumbUrl.isNullOrBlank() && isGoodPhotoUrl(thumbUrl)) {
            images.add(RichMediaImage(thumbUrl, description.ifBlank { displayTitle }))
        }

        if (includeMediaList) {
            for (extra in fetchExtraPhotos(displayTitle, activeLang, images.map { it.url }.toSet())) {
                if (images.size >= MAX_IMAGES) break
                images.add(extra)
            }
        }

        val sentences = rawExtract
            .split(Regex("(?<=[.!?।])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val humanizedSummary = formatFormalBriefingText(sentences)
        val highlights = extractKeyHighlights(description, sentences)
        val stats = extractStructuredStats(description, rawExtract)
        val spoken = sentences.take(2).joinToString(" ").ifBlank { rawExtract.take(180) }

        // Save subject context for instant follow-ups ("his childhood", "career", "companies")
        lastTopicTitle = displayTitle
        lastTopicLang = activeLang
        lastHeroImages = images.toList()
        lastSourceUrl = sourceUrl

        return RichExplanationCard(
            title = displayTitle,
            subtitle = description.replaceFirstChar { it.uppercase() },
            summary = humanizedSummary,
            highlights = highlights,
            images = images,
            sourceUrl = sourceUrl,
            spokenSummary = spoken,
            stats = stats
        )
    }

    /**
     * Pre-warms the full plain-text Wikipedia article in memory so follow-up aspect questions
     * ("explain his childhood", "career", "SpaceX", "family") resolve in <20 ms!
     */
    fun prewarmFullArticle(title: String, lang: String = "en") {
        val key = "$lang|$title"
        synchronized(extractCache) { if (extractCache.containsKey(key)) return }
        fetchAndCacheFullExtract(title, lang)
    }

    private fun fetchAndCacheFullExtract(title: String, lang: String): String? {
        val key = "$lang|$title"
        synchronized(extractCache) { extractCache[key]?.let { return it } }
        val enc = URLEncoder.encode(title.replace(' ', '_'), StandardCharsets.UTF_8.name())
        val body = httpGet("https://$lang.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&redirects=1&titles=$enc&format=json")
            ?: return null
        val text = runCatching {
            val pages = json.parseToJsonElement(body).jsonObject["query"]?.jsonObject?.get("pages")?.jsonObject ?: return null
            pages.values.firstOrNull()?.jsonObject?.get("extract")?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.length > 80 } ?: return null
        synchronized(extractCache) {
            extractCache[key] = text
            while (extractCache.size > 4) {
                val oldest = extractCache.entries.firstOrNull()?.key ?: break
                extractCache.remove(oldest)
            }
        }
        return text
    }

    /**
     * Resolves a follow-up aspect query (e.g. "explain about their childhood detail")
     * against [lastTopicTitle] using exact Wikipedia section slicing!
     */
    fun fetchFollowUpSectionCard(rawQuery: String): RichExplanationCard? {
        val (label, headings) = extractFollowUpAspect(rawQuery) ?: return null
        val title = lastTopicTitle.takeIf { it.isNotBlank() } ?: return null
        val lang = lastTopicLang.ifBlank { "en" }
        val fullText = fetchAndCacheFullExtract(title, lang) ?: return null
        val sectionBody = sliceWikipediaSection(fullText, headings)
            ?.takeIf { it.length >= 60 }
            ?: return null

        val cleanLines = sectionBody
            .replace(Regex("\\s+"), " ")
            .trim()
        val sentences = cleanLines
            .split(Regex("(?<=[.!?।])\\s+"))
            .map { it.trim() }
            .filter { it.length >= 16 }
        if (sentences.isEmpty()) return null

        val briefing = sentences.take(4).joinToString(" ")
        val spoken = sentences.take(3).joinToString(" ")
        val dateStat = Regex("""\b(1[789]\d{2}|20[0-2]\d)\b""").find(briefing)?.value
        val stats = buildList {
            add("SECTION" to label.take(18))
            if (dateStat != null) add("KEY YEAR" to dateStat)
        }

        return RichExplanationCard(
            title = title,
            subtitle = label,
            summary = briefing,
            highlights = listOf(label).plus(listOfNotNull(dateStat?.let { "Key year: $it" })),
            images = lastHeroImages,
            sourceUrl = lastSourceUrl,
            spokenSummary = spoken,
            stats = stats,
            sectionLabel = label
        )
    }

    internal fun sliceWikipediaSection(fullExtract: String, headingCandidates: List<String>): String? {
        val sectionRegex = Regex("""(?m)^(=+)\s*([^=\n]+?)\s*\1\s*$""")
        val matches = sectionRegex.findAll(fullExtract).toList()
        if (matches.isEmpty()) return null

        for (candidate in headingCandidates) {
            val candLow = candidate.lowercase(Locale.US)
            val idx = matches.indexOfFirst { m ->
                val h = m.groupValues[2].trim().lowercase(Locale.US)
                h == candLow || h.contains(candLow) || candLow.contains(h)
            }
            if (idx >= 0) {
                val start = matches[idx].range.last + 1
                val level = matches[idx].groupValues[1].length
                val endMatch = matches.drop(idx + 1).firstOrNull { it.groupValues[1].length <= level }
                val end = endMatch?.range?.first ?: fullExtract.length
                val body = fullExtract.substring(start, end)
                    .replace(sectionRegex, " ")
                    .trim()
                if (body.length >= 40) return body
            }
        }
        return null
    }

    /**
     * Fetches up to [MAX_IMAGES] additional real non-SVG photos asynchronously so the
     * Glass HUD gallery upgrades smoothly without blocking initial display or TTS.
     */
    fun fetchExtraPhotos(
        displayTitle: String,
        lang: String = "en",
        existingUrls: Set<String> = emptySet()
    ): List<RichMediaImage> {
        val encodedTitle = URLEncoder.encode(displayTitle.replace(' ', '_'), StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        val mediaBody = httpGet("https://$lang.wikipedia.org/api/rest_v1/page/media-list/$encodedTitle") ?: return emptyList()
        return parsePracticalPhotosFromMediaList(mediaBody, displayTitle)
            .filter { it.url !in existingUrls }
            .take(MAX_IMAGES)
    }

    private fun resolveBestLangAndTitle(topic: String, preferredLang: String): Pair<String, String>? {
        val primary = searchBestTitle(topic, preferredLang)
        if (primary != null) return preferredLang to primary
        if (preferredLang != "en") {
            val fallback = searchBestTitle(topic, "en")
            if (fallback != null) return "en" to fallback
        }
        return null
    }

    internal fun parsePracticalPhotosFromMediaList(body: String, fallbackCaption: String): List<RichMediaImage> {
        val out = ArrayList<RichMediaImage>()
        runCatching {
            val items = json.parseToJsonElement(body).jsonObject["items"]?.jsonArray ?: return emptyList()
            for (el in items) {
                val obj = el.jsonObject
                if (obj["type"]?.jsonPrimitive?.contentOrNull != "image") continue
                val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (title.endsWith(".svg", ignoreCase = true) || title.contains("logo", ignoreCase = true) ||
                    title.contains("icon", ignoreCase = true) || title.contains("flag", ignoreCase = true) ||
                    title.contains("signature", ignoreCase = true) || title.contains("commons-logo", ignoreCase = true)
                ) {
                    continue
                }
                val srcset = obj["srcset"]?.jsonArray ?: continue
                // Pick crisp mobile-friendly ~480–800px thumbnail (fast download, great quality)
                val chosenSrc = srcset.mapNotNull { s ->
                    val so = s.jsonObject
                    val raw = so["src"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val scale = so["scale"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val full = if (raw.startsWith("//")) "https:$raw" else raw
                    full to scale
                }.firstOrNull { (_, sc) -> sc.contains("2x") || sc.contains("1.5x") }?.first
                    ?: srcset.firstOrNull()?.jsonObject?.get("src")?.jsonPrimitive?.contentOrNull
                        ?.let { if (it.startsWith("//")) "https:$it" else it }
                    ?: continue

                if (!isGoodPhotoUrl(chosenSrc)) continue
                val w = obj["original"]?.jsonObject?.get("width")?.jsonPrimitive?.intOrNull ?: 600
                if (w < 220) continue
                val caption = obj["caption"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                    ?.replace(Regex("<[^>]+>"), "")
                    ?.trim()
                    ?.take(72)
                    .orEmpty()
                    .ifBlank { fallbackCaption }
                out.add(RichMediaImage(chosenSrc, caption))
                if (out.size >= MAX_IMAGES) break
            }
        }
        return out
    }

    private fun isGoodPhotoUrl(url: String): Boolean {
        val low = url.lowercase(Locale.US)
        if (!low.startsWith("https://")) return false
        if (low.endsWith(".svg") || low.contains(".svg.") || low.contains("flag_of_")) return false
        return low.contains(".jpg") || low.contains(".jpeg") || low.contains(".png") || low.contains(".webp")
    }

    private fun formatFormalBriefingText(sentences: List<String>): String {
        if (sentences.isEmpty()) return ""
        return sentences.take(4).joinToString(" ")
    }

    private fun extractKeyHighlights(description: String, sentences: List<String>): List<String> {
        val pills = ArrayList<String>()
        if (description.isNotBlank()) pills.add(description.replaceFirstChar { it.uppercase() }.take(44))
        val yearMatch = Regex("""\b(1[789]\d{2}|20[0-2]\d)\b""").find(sentences.joinToString(" "))?.value
        if (yearMatch != null) pills.add("Key date: $yearMatch")
        return pills.take(2)
    }

    /**
     * Pulls real structured telemetry chips directly from the Wikipedia extract
     * (e.g. `BORN` -> `June 28, 1971`, `TEETH` -> `30`, `FOUNDED` -> `2002`).
     */
    internal fun extractStructuredStats(description: String, rawExtract: String): List<Pair<String, String>> {
        val stats = ArrayList<Pair<String, String>>()
        val bornFull = Regex("""\bborn\s+([A-Z][a-z]+\s+\d{1,2},\s+\d{4}|\d{1,2}\s+[A-Z][a-z]+\s+\d{4})""")
            .find(rawExtract)?.groupValues?.getOrNull(1)
        if (bornFull != null) {
            stats.add("BORN" to bornFull.trim())
        } else {
            val bornYear = Regex("""\bborn\b[^.]{0,30}\b(1[789]\d{2}|20[0-2]\d)\b""")
                .find(rawExtract)?.groupValues?.getOrNull(1)
            if (bornYear != null) stats.add("BORN" to bornYear)
        }

        val teethMatch = Regex("""\b(\d{1,3})\s+(?:permanent\s+|adult\s+)?teeth\b""", RegexOption.IGNORE_CASE)
            .find(rawExtract)?.groupValues?.getOrNull(1)
        if (teethMatch != null) stats.add("TEETH" to "$teethMatch total")

        val foundedMatch = Regex("""\bfounded\s+(?:in\s+)?(1[789]\d{2}|20[0-2]\d)\b""", RegexOption.IGNORE_CASE)
            .find(rawExtract)?.groupValues?.getOrNull(1)
        if (foundedMatch != null && stats.size < 3) stats.add("FOUNDED" to foundedMatch)

        if (description.isNotBlank() && stats.size < 3) {
            val shortRole = description.split(Regex("""\s+(?:and|who|in)\s+"""), limit = 2).first().trim()
                .replaceFirstChar { it.uppercase() }
            // Only show crisp, clean role tags — never truncated quotes or prose snippets!
            if (shortRole.length in 3..22 && !shortRole.contains('"') && !shortRole.contains(',') &&
                !shortRole.contains('।') && !shortRole.contains('.') && !shortRole.contains(':')
            ) {
                stats.add("CLASS" to shortRole)
            }
        }
        return stats.take(3)
    }

    /**
     * Strict relevance gate: ensures Wikipedia search never returns unrelated garbage pages
     * (e.g. searching "him" or an unknown username like "balaram-reddykyd").
     */
    internal fun isTitleRelevantToTopic(queryTopic: String, candidateTitle: String): Boolean {
        val cleanedQuery = ParallelKnowledgeMatrix.cleanVoiceSubject(queryTopic)
        val qNorm = cleanedQuery.lowercase(Locale.US).replace(Regex("[^a-z0-9\\u0900-\\u097f\\s]"), " ").trim()
        val tNorm = candidateTitle.lowercase(Locale.US).replace(Regex("[^a-z0-9\\u0900-\\u097f\\s]"), " ").trim()
        if (qNorm.isEmpty() || tNorm.isEmpty()) return false
        if (tNorm == qNorm || tNorm.contains(qNorm) || qNorm.contains(tNorm)) return true

        val stopWords = setOf("the", "and", "for", "with", "about", "from", "into", "of", "in", "on", "to", "is", "are", "was")
        val qTokens = qNorm.split(Regex("\\s+")).filter { it.length >= 2 && it !in stopWords }
        if (qTokens.isEmpty()) return false
        val tTokens = tNorm.split(Regex("\\s+")).filter { it.length >= 2 }

        val matched = qTokens.count { qt ->
            tTokens.any { tt ->
                tt == qt ||
                    (qt.length >= 4 && tt.startsWith(qt.take(qt.length - 1))) ||
                    (tt.length >= 4 && qt.startsWith(tt.take(tt.length - 1)))
            }
        }
        return matched * 2 >= qTokens.size
    }

    private fun searchBestTitle(topic: String, lang: String): String? {
        val enc = URLEncoder.encode(topic, StandardCharsets.UTF_8.name())
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$enc&srlimit=3&format=json"
        val body = httpGet(url) ?: return null
        return runCatching {
            val arr = json.parseToJsonElement(body).jsonObject["query"]?.jsonObject
                ?.get("search")?.jsonArray ?: return null
            arr.mapNotNull { it.jsonObject["title"]?.jsonPrimitive?.contentOrNull }
                .firstOrNull { candidate -> isTitleRelevantToTopic(topic, candidate) }
        }.getOrNull()
    }

    fun getCachedBitmap(url: String): Bitmap? = bitmapCache.get(url)

    /**
     * Downloads and downsamples a practical photo safely for smooth mobile card rendering.
     */
    fun loadBitmap(url: String, maxDimPx: Int = 720): Bitmap? {
        bitmapCache.get(url)?.let { return it }
        // Support local image files generated by AntiGem or captured by Camera
        if (url.startsWith("file://") || url.startsWith("/")) {
            val path = url.removePrefix("file://")
            val file = java.io.File(path)
            if (!file.isFile || file.length() <= 64L) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDimPx) {
                    sample *= 2
                }
                val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                if (bmp != null) bitmapCache.put(url, bmp)
                bmp
            }.getOrNull()
        }
        if (!url.startsWith("https://")) return null
        return runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDimPx) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (bmp != null) {
                bitmapCache.put(url, bmp)
            }
            bmp
        }.getOrNull()
    }

    private fun httpGet(urlStr: String): String? = runCatching {
        var current = urlStr
        repeat(4) {
            if (!current.startsWith("https://")) return null
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) return null
                current = java.net.URI(current).resolve(loc).toASCIIString()
                return@repeat
            }
            val body = if (code in 200..299) {
                conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            } else null
            conn.disconnect()
            return body
        }
        null
    }.getOrNull()
}
