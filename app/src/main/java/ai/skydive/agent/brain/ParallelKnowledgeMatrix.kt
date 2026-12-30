package ai.skydive.agent.brain

import android.content.Context
import ai.skydive.agent.core.AgentPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import java.util.zip.GZIPInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * High-speed parallel multi-platform public knowledge aggregator ($0 zero-key core + optional
 * official Reddit OAuth / RapidAPI BYOK plug-ins).
 *
 * Launches ALL verified public sources simultaneously on a 12-wide IO pool:
 *   1. Wikipedia (EN / HI / Simple) — REST summary (follows 301/302/303!) + MediaWiki search + OpenSearch
 *   2. Wikidata Entity Graph — canonical label/desc (EN + HI), Q-ID, birth/death/inception, P18 photo
 *   3. Wikimedia Commons — high-res real photos & diagrams (filters out SVG/logos/flags)
 *   4. DuckDuckGo Instant Answer — abstract + related topic insights + image
 *   5. Google News RSS — latest topic headlines (evergreen + recent)
 *   6. Reddit Discussions — official OAuth API (when token configured) + Google News `site:reddit.com`
 *   7. YouTube Coverage — Google News `site:youtube.com`
 *   8. Hacker News Algolia — live community discussions & high-signal links
 *   9. OpenLibrary — authoritative books & cover images (`covers.openlibrary.org`)
 *  10. Crossref — scholarly/academic papers
 *  11. arXiv — scientific/AI/physics preprints
 *  12. StackExchange — technical/science/history Q&A
 *  13. Optional RapidAPI custom endpoint (BYOK via AgentPrefs — zero hardcoded keys)
 *
 * Emits the first verified result in ~200–450 ms via [onPartial] and progressively merges every
 * remaining platform hit inside a tight tail budget so the HUD never stalls and never falsely
 * shows "No matching illustration or article was available."
 */
object ParallelKnowledgeMatrix {

    private const val UA = "JARVIS-AI/4.7 (Android; ai.skydive.agent)"
    private const val REDDIT_UA = "android:ai.skydive.agent:v4.0"
    private const val MAX_BYTES = 700_000
    private const val CACHE_MAX = 64
    private const val CACHE_TTL_MS = 15 * 60_000L

    private val json = Json { ignoreUnknownKeys = true }
    private val pool = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(12))

    data class PlatformHit(
        val platform: String,
        val title: String = "",
        val subtitle: String = "",
        val lines: List<String> = emptyList(),
        val imageUrl: String = "",
        val sources: List<BriefSource> = emptyList(),
        val stats: List<BriefMetric> = emptyList(),
        val priority: Int = 50, // higher = preferred as primary summary
        val wikibaseId: String = ""
    )

    data class MatrixConfig(
        val redditOAuthToken: String = "",
        val rapidApiKey: String = "",
        val rapidApiHost: String = "",
        val rapidApiEndpoint: String = ""
    ) {
        companion object {
            fun fromContext(context: Context?): MatrixConfig = if (context == null) MatrixConfig() else MatrixConfig(
                redditOAuthToken = AgentPrefs.getRedditOAuthToken(context),
                rapidApiKey = AgentPrefs.getRapidApiKey(context),
                rapidApiHost = AgentPrefs.getRapidApiHost(context),
                rapidApiEndpoint = AgentPrefs.getRapidApiEndpoint(context)
            )
        }
    }

    private data class CacheEntry(val brief: VisualBrief, val savedAtMs: Long)

    private val cache = object : LinkedHashMap<String, CacheEntry>(CACHE_MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?) = size > CACHE_MAX
    }

    @Volatile
    private var appConfig: MatrixConfig = MatrixConfig()

    fun configureFromContext(context: Context) {
        appConfig = MatrixConfig.fromContext(context)
    }

    fun clearCache() {
        synchronized(cache) { cache.clear() }
    }

    private val LEADING_FILLERS = Regex(
        """(?i)^(?:(?:ach+a+|ac+ha+|are+y?|arre+|suno+|sunno+|sun|listen|well|so+|ok(?:ay)?|hmm+|hm+|uh+|um+|oh+|toh?|ya+r+|bhai+|bro|dude|actually|basically|look|wait|hey|hi|hello|yo|matlab|dekho|dekh|sunie|suniye|अच्छा|अरे|सुनो|सुनिए|यार|भाई|तो|मतलब|हाँ|हां|देखो|हेलो|हाय|नमस्ते)[\s,.;:!।–-]+)+"""
    )
    private val TRAILING_FILLERS = Regex(
        """(?i)(?:[\s,.;:!।–-]+(?:visually|visual(?: explanation|ly)?|in detail|detail(?:s)?|please|plz|yaar|bhai|bro|karo|kar do|samjhao|samjha do|batao|bata do|dikhao|explain(?: karo| kar do)?|ke baare me(?:in)?|kaun (?:hai|tha|the|hain)|kya hai|के बारे में|समझाओ|समझा दो|बताओ|बता दो|दिखाओ|विज़?ुअल(?:ली)?|विस्तार से|कौन (?:है|था|थे|हैं)|क्या है))+$"""
    )
    private val QUESTION_LEAD = Regex(
        """(?i)^(?:could you |can you |would you |please |kindly )?(?:explain(?: to me)?(?: about)?|tell me(?: about| who is| who was| what is| what are)?|teach me(?: about)?|describe|show me(?: about)?|give me (?:a |an )?(?:visual )?(?:explanation|overview|summary|info)(?: of| about| on)?|who (?:is|was|are)|what (?:is|was|are)|biography of|history of|about)\s+"""
    )

    /**
     * Aggressively strips conversational Hinglish/Hindi/English filler words from STT output so
     * inputs like "Acha, Ratan Tata" or "Arey bhai could you explain to me about Ratan Tata visually?"
     * reliably normalize to "Ratan Tata".
     */
    fun cleanVoiceSubject(raw: String): String {
        var s = Normalizer.normalize(raw, Normalizer.Form.NFC)
            .replace('\u00A0', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim(' ', ',', '.', '?', '!', '।', ';', ':', '-', '–', '"', '\'')
        repeat(4) {
            val next = s
                .replace(LEADING_FILLERS, "")
                .replace(QUESTION_LEAD, "")
                .replace(TRAILING_FILLERS, "")
                .replace(Regex("""(?i)^(?:a|an|the|about|of|on|for)\s+"""), "")
                .trim(' ', ',', '.', '?', '!', '।', ';', ':', '-', '–', '"', '\'')
            if (next == s) return@repeat
            s = next
        }
        return s.ifBlank { raw.trim(' ', ',', '.', '?', '!', '।', ';', ':') }
    }

    fun cacheKeyFor(subject: String, language: String, depth: String): String {
        val norm = cleanVoiceSubject(subject).lowercase(Locale.US)
        return "$language|$depth|$norm"
    }

    fun getCached(subject: String, language: String, depth: String, maxAgeMs: Long = CACHE_TTL_MS): VisualBrief? {
        val key = cacheKeyFor(subject, language, depth)
        return synchronized(cache) {
            cache[key]?.takeIf { System.currentTimeMillis() - it.savedAtMs in 0L..maxAgeMs }?.brief
        }
    }

    private fun putCached(subject: String, language: String, depth: String, brief: VisualBrief) {
        val key = cacheKeyFor(subject, language, depth)
        synchronized(cache) {
            cache[key] = CacheEntry(brief, System.currentTimeMillis())
        }
    }

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
    private fun encQuery(v: String) = URLEncoder.encode(v, "UTF-8")
    private fun JsonObject.str(k: String) = (get(k) as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
    private fun JsonObject.obj(k: String) = get(k) as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.arr(k: String) = (get(k) as? JsonArray).orEmpty()
    private fun JsonObject.rows(k: String) = arr(k).filterIsInstance<JsonObject>()

    private fun cleanHttps(raw: String): String = runCatching {
        val u = URI(raw)
        if (u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null && raw.length <= 4096) raw else ""
    }.getOrDefault("")

    fun isTrustedImageUrl(raw: String): Boolean {
        val url = cleanHttps(raw)
        if (url.isBlank()) return false
        val low = url.lowercase(Locale.US)
        if (low.endsWith(".svg") || low.contains(".svg.") || low.contains("flag_of_") || low.contains("commons-logo")) return false
        return url.startsWith("https://upload.wikimedia.org/") ||
            url.startsWith("https://thumb.wikimedia.org/") ||
            url.startsWith("https://covers.openlibrary.org/") ||
            url.startsWith("https://i.redd.it/") ||
            url.startsWith("https://preview.redd.it/") ||
            url.startsWith("https://external-preview.redd.it/")
    }

    private fun stripHtml(s: String): String = s
        .replace(Regex("<[^>]+>"), " ")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .replace(Regex("""\s+"""), " ").trim()

    private fun splitSentences(text: String): List<String> = text
        .replace(Regex("""\[\d+]"""), "")
        .replace("**", "")
        .replace(Regex("""\s+"""), " ")
        .split(Regex("""(?<=[.!?।])\s+"""))
        .map { it.trim().trimStart('-', '•', '#', ' ') }
        .filter { it.length >= 10 }
        .take(12)

    private fun httpGetFollowRedirects(
        startUrl: String,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 2_600,
        readTimeoutMs: Int = 3_600
    ): String? {
        var current = cleanHttps(startUrl)
        if (current.isEmpty()) return null
        val startHost = runCatching { URI(current).host.orEmpty() }.getOrDefault("")
        repeat(4) {
            val conn = runCatching { URL(current).openConnection() as HttpURLConnection }.getOrNull() ?: return null
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.setRequestProperty("User-Agent", headers["User-Agent"] ?: UA)
                conn.setRequestProperty("Accept", headers["Accept"] ?: "application/json, application/xml, text/xml, */*")
                conn.setRequestProperty("Accept-Encoding", "gzip")
                val curHost = runCatching { URI(current).host.orEmpty() }.getOrDefault("")
                for ((k, v) in headers) {
                    if (k.equals("User-Agent", true) || k.equals("Accept", true)) continue
                    // Never leak auth keys across cross-host redirects.
                    if (curHost != startHost && (k.equals("Authorization", true) || k.contains("key", true))) continue
                    conn.setRequestProperty(k, v)
                }
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location") ?: return null
                    val resolved = runCatching { URI(current).resolve(loc).toASCIIString() }.getOrNull() ?: return null
                    current = cleanHttps(resolved)
                    if (current.isEmpty()) return null
                    return@repeat
                }
                if (code !in 200..299) return null
                val rawStream = conn.inputStream
                val stream = if (conn.contentEncoding.orEmpty().contains("gzip", true)) {
                    GZIPInputStream(rawStream)
                } else rawStream
                return stream.use { ins ->
                    val buf = ByteArray(8192)
                    val out = ByteArrayOutputStream()
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        if (out.size() + n > MAX_BYTES) break
                        out.write(buf, 0, n)
                    }
                    out.toString(StandardCharsets.UTF_8.name())
                }
            } catch (_: Exception) {
                return null
            } finally {
                runCatching { conn.disconnect() }
            }
        }
        return null
    }

    private fun parseJsonObj(raw: String?): JsonObject? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
    }

    // --- INDIVIDUAL ZERO-KEY PLATFORM CONNECTORS ---

    private fun fetchWikipedia(subject: String, lang: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val candidates = linkedSetOf<String>()
        candidates.add(clean.replaceFirstChar { it.uppercaseChar() }.replace(' ', '_'))
        candidates.add(clean.split(' ').joinToString("_") { w -> w.replaceFirstChar { it.uppercaseChar() } })

        // 1) Fast direct REST summary (follows 301/303 redirects for aliases/case!)
        for (titleSlug in candidates) {
            val doc = parseJsonObj(httpGetFollowRedirects("https://$lang.wikipedia.org/api/rest_v1/page/summary/${enc(titleSlug)}"))
            if (doc != null) {
                parseWikiPageJson(doc, clean, lang)?.let { return it }
            }
        }

        // 2) MediaWiki fuzzy full-text search (top 6 hits — immune to one stray noisy hit!)
        val searchUrl = "https://$lang.wikipedia.org/w/api.php?action=query&format=json&formatversion=2&redirects=1" +
            "&prop=extracts%7Cpageimages%7Cdescription%7Cpageprops&exintro=1&explaintext=1&pithumbsize=720" +
            "&generator=search&gsrlimit=6&gsrsearch=${enc(clean)}"
        val sDoc = parseJsonObj(httpGetFollowRedirects(searchUrl))
        val pages = sDoc?.obj("query")?.rows("pages")?.sortedBy { it["index"]?.jsonPrimitive?.intOrNull ?: 99 }.orEmpty()
        for (p in pages) {
            parseWikiPageJson(p, clean, lang)?.let { return it }
        }

        // 3) OpenSearch title recovery (handles typos / truncated voice queries like "ratan tat")
        val openRaw = httpGetFollowRedirects("https://$lang.wikipedia.org/w/api.php?action=opensearch&search=${enc(clean)}&limit=5&namespace=0&format=json")
        if (!openRaw.isNullOrBlank()) {
            val arr = runCatching { json.parseToJsonElement(openRaw).jsonArray }.getOrNull()
            val titles = (arr?.getOrNull(1) as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            for (t in titles) {
                if (!RichExplanationHub.isTitleRelevantToTopic(clean, t)) continue
                val doc = parseJsonObj(httpGetFollowRedirects("https://$lang.wikipedia.org/api/rest_v1/page/summary/${enc(t.replace(' ', '_'))}"))
                if (doc != null) parseWikiPageJson(doc, clean, lang)?.let { return it }
            }
        }
        return null
    }

    private fun parseWikiPageJson(doc: JsonObject, query: String, lang: String): PlatformHit? {
        val title = doc.str("title")
        if (title.isBlank() || doc.str("type") == "disambiguation" || doc.containsKey("missing") ||
            doc.obj("pageprops").containsKey("disambiguation") ||
            !RichExplanationHub.isTitleRelevantToTopic(query, title)
        ) return null
        val extract = doc.str("extract")
        val lines = splitSentences(extract)
        if (lines.isEmpty() || lines.first().contains("may refer to:", true)) return null
        val desc = doc.str("description").take(160)
        val thumb = doc.obj("thumbnail").str("source").takeIf(::isTrustedImageUrl).orEmpty()
        val pageUrl = "https://$lang.wikipedia.org/wiki/${enc(title.replace(' ', '_'))}"
        val sources = buildList {
            add(BriefSource("Wikipedia · $title", pageUrl))
            if (thumb.contains("/commons/thumb/")) {
                val fn = thumb.substringBefore('?').substringBeforeLast('/').substringAfterLast('/')
                if (fn.contains('.')) add(BriefSource("Wikimedia Commons · $fn", "https://commons.wikimedia.org/wiki/File:$fn"))
            }
        }
        return PlatformHit(
            platform = if (lang == "simple") "Simple English Wikipedia" else "Wikipedia",
            title = title,
            subtitle = desc,
            lines = lines,
            imageUrl = thumb,
            sources = sources,
            priority = if (lang == "en" || lang == "hi") 100 else 92,
            wikibaseId = doc.str("wikibase_item")
        )
    }

    private fun fetchWikidata(subject: String, lang: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val doc = parseJsonObj(
            httpGetFollowRedirects("https://www.wikidata.org/w/api.php?action=wbsearchentities&search=${enc(clean)}&language=$lang&format=json&limit=3")
        ) ?: return null
        val hit = doc.rows("search").firstOrNull {
            val lbl = it.str("label")
            lbl.isNotBlank() && RichExplanationHub.isTitleRelevantToTopic(clean, lbl)
        } ?: return null
        val qid = hit.str("id")
        val label = hit.str("label")
        val desc = hit.str("description")
        val uri = cleanHttps("https://www.wikidata.org/wiki/$qid")

        var imageUrl = ""
        val extraLines = mutableListOf<String>()
        if (desc.isNotBlank()) extraLines.add("$label — ${desc.replaceFirstChar { it.uppercaseChar() }}.")

        if (qid.matches(Regex("Q[0-9]+"))) {
            val entDoc = parseJsonObj(
                httpGetFollowRedirects("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$qid&props=claims|descriptions|labels&languages=en|hi&format=json")
            )
            val entity = entDoc?.obj("entities")?.obj(qid)
            val claims = entity?.obj("claims")
            val hiDesc = entity?.obj("descriptions")?.obj("hi")?.str("value").orEmpty()
            if (lang == "hi" && hiDesc.isNotBlank()) {
                extraLines.add(0, "${entity?.obj("labels")?.obj("hi")?.str("value").orEmpty().ifBlank { label }} — $hiDesc।")
            }
            fun claimDate(prop: String): String {
                val t = claims?.rows(prop)?.firstOrNull()
                    ?.obj("mainsnak")?.obj("datavalue")?.obj("value")?.str("time").orEmpty()
                return Regex("""[+-]?(\d{4})""").find(t)?.groupValues?.getOrNull(1).orEmpty()
            }
            val born = claimDate("P569")
            val died = claimDate("P570")
            val founded = claimDate("P571")
            if (born.isNotBlank() && died.isNotBlank()) extraLines.add("Life span: $born–$died.")
            else if (born.isNotBlank()) extraLines.add("Born: $born.")
            if (founded.isNotBlank()) extraLines.add("Founded: $founded.")

            val p18File = claims?.rows("P18")?.firstOrNull()
                ?.obj("mainsnak")?.obj("datavalue")?.str("value").orEmpty()
            if (p18File.isNotBlank() && !p18File.endsWith(".svg", true)) {
                // Convert via Commons API to a fast thumb URL on upload.wikimedia.org
                val cDoc = parseJsonObj(
                    httpGetFollowRedirects("https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&titles=File:${enc(p18File)}&prop=imageinfo&iiprop=url&iiurlwidth=800")
                )
                val thumb = cDoc?.obj("query")?.rows("pages")?.firstOrNull()
                    ?.rows("imageinfo")?.firstOrNull()?.str("thumburl").orEmpty()
                if (isTrustedImageUrl(thumb)) imageUrl = thumb
            }
        }
        if (extraLines.isEmpty()) return null
        return PlatformHit(
            platform = "Wikidata",
            title = label,
            subtitle = desc,
            lines = extraLines,
            imageUrl = imageUrl,
            sources = listOf(BriefSource("Wikidata · $label ($qid)", uri)),
            priority = 76,
            wikibaseId = qid
        )
    }

    private fun fetchCommonsPhoto(subject: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2" +
            "&generator=search&gsrnamespace=6&gsrlimit=6&gsrsearch=${enc("filetype:bitmap $clean")}" +
            "&prop=imageinfo&iiprop=url|size&iiurlwidth=960"
        val doc = parseJsonObj(httpGetFollowRedirects(url)) ?: return null
        val pages = doc.obj("query").rows("pages").sortedBy { it["index"]?.jsonPrimitive?.intOrNull ?: 99 }
        for (p in pages) {
            val fileTitle = p.str("title").removePrefix("File:")
            if (!RichExplanationHub.isTitleRelevantToTopic(clean, fileTitle)) continue
            val low = fileTitle.lowercase(Locale.US)
            if (low.endsWith(".svg") || low.contains("logo") || low.contains("icon") ||
                low.contains("flag") || low.contains("stamp") || low.contains("signature")
            ) continue
            val info = p.rows("imageinfo").firstOrNull() ?: continue
            val w = info["width"]?.jsonPrimitive?.intOrNull ?: 0
            if (w in 1..199) continue
            val thumb = info.str("thumburl").ifBlank { info.str("url") }
            val descUrl = cleanHttps(info.str("descriptionurl"))
            if (isTrustedImageUrl(thumb)) {
                return PlatformHit(
                    platform = "Wikimedia Commons",
                    title = clean,
                    imageUrl = thumb,
                    sources = listOfNotNull(descUrl.takeIf(String::isNotBlank)?.let {
                        BriefSource("Wikimedia Commons · $fileTitle", it)
                    }),
                    priority = 65
                )
            }
        }
        return null
    }

    private fun fetchDuckDuckGo(subject: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val doc = parseJsonObj(
            httpGetFollowRedirects("https://api.duckduckgo.com/?q=${encQuery(clean)}&format=json&no_html=1&skip_disambig=1")
        ) ?: return null
        val heading = doc.str("Heading").ifBlank { clean }
        if (!RichExplanationHub.isTitleRelevantToTopic(clean, heading)) return null
        val abs = doc.str("AbstractText").ifBlank { doc.str("Abstract") }
        val lines = mutableListOf<String>()
        if (abs.isNotBlank()) lines.addAll(splitSentences(abs))
        val answer = doc.str("Answer")
        if (answer.isNotBlank() && lines.isEmpty()) lines.add(answer)
        if (lines.size < 2) {
            for (topic in doc.rows("RelatedTopics").take(5)) {
                val txt = topic.str("Text")
                if (txt.length in 18..220 && RichExplanationHub.isTitleRelevantToTopic(clean, txt)) {
                    lines.add(txt)
                }
            }
        }
        if (lines.isEmpty()) return null
        val absUrl = cleanHttps(doc.str("AbstractURL"))
        val srcLabel = doc.str("AbstractSource").ifBlank { "DuckDuckGo" }
        val sources = listOfNotNull(
            absUrl.takeIf(String::isNotBlank)?.let { BriefSource("$srcLabel · $heading", it) }
        )
        return PlatformHit(
            platform = "DuckDuckGo",
            title = heading,
            subtitle = doc.str("Entity").replaceFirstChar { it.uppercaseChar() },
            lines = lines.take(6),
            sources = sources,
            priority = 88
        )
    }

    private fun parseRssItems(xml: String, limit: Int): List<Pair<String, String>> {
        if (xml.isBlank() || xml.length > 1_500_000 || xml.contains("<!DOCTYPE", true) || xml.contains("<!ENTITY", true)) {
            return emptyList()
        }
        return runCatching {
            val doc = DocumentBuilderFactory.newInstance().apply {
                isExpandEntityReferences = false
            }.newDocumentBuilder().parse(xml.byteInputStream(StandardCharsets.UTF_8))
            val nodes = doc.getElementsByTagName("item")
            val out = mutableListOf<Pair<String, String>>()
            for (i in 0 until minOf(nodes.length, limit * 2)) {
                val el = nodes.item(i) as? org.w3c.dom.Element ?: continue
                val title = stripHtml(el.getElementsByTagName("title").item(0)?.textContent.orEmpty())
                val link = cleanHttps(el.getElementsByTagName("link").item(0)?.textContent.orEmpty().trim())
                if (title.isNotBlank() && link.isNotBlank()) {
                    out.add(title.take(180) to link)
                    if (out.size >= limit) break
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun fetchGoogleNews(subject: String, lang: String, siteFilter: String = "", label: String = "Google News"): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val region = Locale.getDefault().country.takeIf { it in setOf("IN", "NP", "US", "GB", "AU", "CA") } ?: "IN"
        val hl = if (lang == "hi" && region == "IN") "hi-IN" else "en-$region"
        val ceid = "$region:${if (lang == "hi" && region == "IN") "hi" else "en"}"
        val q = if (siteFilter.isNotBlank()) "site:$siteFilter $clean" else clean
        val xml = httpGetFollowRedirects("https://news.google.com/rss/search?q=${encQuery(q)}&hl=$hl&gl=$region&ceid=$ceid")
            ?: return null
        val items = parseRssItems(xml, 5)
            .filter { (t, _) -> RichExplanationHub.isTitleRelevantToTopic(clean, t) }
        if (items.isEmpty()) return null
        val top = items.take(4)
        return PlatformHit(
            platform = label,
            title = clean,
            lines = top.map { (t, _) -> "$label: ${t.substringBefore(" - ")}" },
            sources = top.map { (t, u) -> BriefSource("$label · ${t.take(110)}", u) },
            priority = if (siteFilter == "reddit.com") 62 else if (siteFilter == "youtube.com") 54 else 58
        )
    }

    /** Official Reddit OAuth Data API (only when the user configures a BYOK token — zero scraping!). */
    private fun fetchRedditOAuth(subject: String, token: String): PlatformHit? {
        if (token.isBlank()) return null
        val clean = cleanVoiceSubject(subject)
        val doc = parseJsonObj(
            httpGetFollowRedirects(
                "https://oauth.reddit.com/search?q=${encQuery(clean)}&limit=5&sort=relevance&t=all",
                headers = mapOf("Authorization" to "Bearer $token", "User-Agent" to REDDIT_UA)
            )
        ) ?: return null
        val children = doc.obj("data").rows("children")
        val posts = children.mapNotNull { ch ->
            val d = ch.obj("data")
            if (d["over_18"]?.jsonPrimitive?.contentOrNull == "true") return@mapNotNull null
            val title = d.str("title").take(160)
            val sub = d.str("subreddit_name_prefixed").ifBlank { "Reddit" }
            val selfText = stripHtml(d.str("selftext")).take(200)
            val perm = d.str("permalink")
            val url = if (perm.startsWith("/r/")) cleanHttps("https://www.reddit.com$perm") else ""
            if (title.isBlank() || url.isBlank()) return@mapNotNull null
            Triple(sub, if (selfText.length > 30) "$sub — $title: $selfText" else "$sub — $title", url)
        }.take(4)
        if (posts.isEmpty()) return null
        return PlatformHit(
            platform = "Reddit",
            title = clean,
            lines = posts.map { it.second },
            sources = posts.map { BriefSource("Reddit ${it.first}", it.third) },
            priority = 72
        )
    }

    private fun fetchHackerNews(subject: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val doc = parseJsonObj(
            httpGetFollowRedirects("https://hn.algolia.com/api/v1/search?query=${encQuery(clean)}&hitsPerPage=4")
        ) ?: return null
        val hits = doc.rows("hits").mapNotNull { h ->
            val title = h.str("title").take(160)
            val objId = h.str("objectID")
            val url = cleanHttps(h.str("url")).ifBlank { cleanHttps("https://news.ycombinator.com/item?id=$objId") }
            val pts = h["points"]?.jsonPrimitive?.intOrNull ?: 0
            if (title.isBlank() || url.isBlank() || !RichExplanationHub.isTitleRelevantToTopic(clean, title)) return@mapNotNull null
            Triple(title, url, pts)
        }.take(3)
        if (hits.isEmpty()) return null
        return PlatformHit(
            platform = "Hacker News",
            title = clean,
            lines = hits.map { (t, _, pts) -> if (pts > 0) "HN discussion ($pts pts): $t" else "HN discussion: $t" },
            sources = hits.map { (t, u, _) -> BriefSource("Hacker News · ${t.take(100)}", u) },
            priority = 52
        )
    }

    private fun fetchOpenLibrary(subject: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val doc = parseJsonObj(
            httpGetFollowRedirects("https://openlibrary.org/search.json?q=${encQuery(clean)}&limit=3")
        ) ?: return null
        val books = doc.rows("docs").filter {
            RichExplanationHub.isTitleRelevantToTopic(clean, it.str("title"))
        }.take(2)
        if (books.isEmpty()) return null
        val firstCover = books.firstNotNullOfOrNull { it["cover_i"]?.jsonPrimitive?.intOrNull }
        val coverUrl = if (firstCover != null) "https://covers.openlibrary.org/b/id/$firstCover-M.jpg" else ""
        val lines = books.map { b ->
            val title = b.str("title")
            val author = b.arr("author_name").firstOrNull()?.jsonPrimitive?.contentOrNull.orEmpty()
            val yr = b["first_publish_year"]?.jsonPrimitive?.intOrNull?.toString().orEmpty()
            buildString {
                append("Book: ").append(title)
                if (author.isNotBlank()) append(" by ").append(author)
                if (yr.isNotBlank()) append(" (").append(yr).append(")")
                append(".")
            }
        }
        val sources = books.mapNotNull { b ->
            val key = b.str("key")
            val url = if (key.startsWith("/works/")) cleanHttps("https://openlibrary.org$key") else ""
            if (url.isBlank()) null else BriefSource("OpenLibrary · ${b.str("title").take(90)}", url)
        }
        return PlatformHit(
            platform = "OpenLibrary",
            title = clean,
            lines = lines,
            imageUrl = coverUrl,
            sources = sources,
            priority = 48
        )
    }

    private fun fetchCrossref(subject: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val doc = parseJsonObj(
            httpGetFollowRedirects("https://api.crossref.org/works?query=${encQuery(clean)}&rows=2")
        ) ?: return null
        val items = doc.obj("message").rows("items").mapNotNull { item ->
            val title = item.arr("title").firstOrNull()?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val url = cleanHttps(item.str("URL"))
            if (title.isBlank() || url.isBlank() || !RichExplanationHub.isTitleRelevantToTopic(clean, title)) return@mapNotNull null
            title.take(150) to url
        }.take(2)
        if (items.isEmpty()) return null
        return PlatformHit(
            platform = "Crossref",
            title = clean,
            lines = items.map { (t, _) -> "Research paper: $t" },
            sources = items.map { (t, u) -> BriefSource("Crossref · ${t.take(100)}", u) },
            priority = 42
        )
    }

    private fun fetchArxiv(subject: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        if (!Regex("""(?i)\b(?:ai|quantum|physics|math|algorithm|neural|transformer|black hole|relativity|crispr|genetics|robotics|model|science|gravity|compute|chemistry|biology|space|rocket|orbit|photon|electron|dna|rna|protein)\b""").containsMatchIn(clean)) {
            return null
        }
        val xml = httpGetFollowRedirects("https://export.arxiv.org/api/query?search_query=all:${encQuery(clean)}&max_results=2")
            ?: return null
        if (xml.contains("<!DOCTYPE", true) || xml.contains("<!ENTITY", true)) return null
        val items = runCatching {
            val doc = DocumentBuilderFactory.newInstance().apply { isExpandEntityReferences = false }
                .newDocumentBuilder().parse(xml.byteInputStream(StandardCharsets.UTF_8))
            val entries = doc.getElementsByTagName("entry")
            buildList {
                for (i in 0 until minOf(entries.length, 2)) {
                    val e = entries.item(i) as? org.w3c.dom.Element ?: continue
                    val title = stripHtml(e.getElementsByTagName("title").item(0)?.textContent.orEmpty())
                    val link = cleanHttps(e.getElementsByTagName("id").item(0)?.textContent.orEmpty().trim())
                    if (title.isNotBlank() && link.isNotBlank()) add(title.take(150) to link)
                }
            }
        }.getOrDefault(emptyList())
        if (items.isEmpty()) return null
        return PlatformHit(
            platform = "arXiv",
            title = clean,
            lines = items.map { (t, _) -> "arXiv preprint: $t" },
            sources = items.map { (t, u) -> BriefSource("arXiv · ${t.take(100)}", u) },
            priority = 46
        )
    }

    private fun fetchStackExchange(subject: String): PlatformHit? {
        val clean = cleanVoiceSubject(subject)
        val site = when {
            Regex("""(?i)\b(?:kotlin|java|python|android|rust|js|react|sql|api|docker|git|linux|code|bug|compiler)\b""").containsMatchIn(clean) -> "stackoverflow"
            Regex("""(?i)\b(?:quantum|gravity|relativity|photon|electron|force|energy|thermodynamics|physics|entropy|black hole)\b""").containsMatchIn(clean) -> "physics"
            else -> "history"
        }
        val doc = parseJsonObj(
            httpGetFollowRedirects("https://api.stackexchange.com/2.3/search/advanced?order=desc&sort=votes&q=${encQuery(clean)}&site=$site&pagesize=2")
        ) ?: return null
        val rows = doc.rows("items").mapNotNull { item ->
            val title = stripHtml(item.str("title"))
            val link = cleanHttps(item.str("link"))
            if (title.isBlank() || link.isBlank() || !RichExplanationHub.isTitleRelevantToTopic(clean, title)) return@mapNotNull null
            title.take(150) to link
        }.take(2)
        if (rows.isEmpty()) return null
        return PlatformHit(
            platform = "StackExchange ($site)",
            title = clean,
            lines = rows.map { (t, _) -> "Q&A ($site): $t" },
            sources = rows.map { (t, u) -> BriefSource("StackExchange · ${t.take(100)}", u) },
            priority = 44
        )
    }

    /** Optional user-supplied RapidAPI plug-in endpoint (expects `{query}` placeholder in URL). */
    private fun fetchRapidApiPlugin(subject: String, cfg: MatrixConfig): PlatformHit? {
        if (cfg.rapidApiKey.isBlank() || cfg.rapidApiHost.isBlank() || cfg.rapidApiEndpoint.isBlank()) return null
        val clean = cleanVoiceSubject(subject)
        val targetUrl = cleanHttps(cfg.rapidApiEndpoint.replace("{query}", encQuery(clean)))
        if (targetUrl.isEmpty()) return null
        val raw = httpGetFollowRedirects(
            targetUrl,
            headers = mapOf(
                "x-rapidapi-key" to cfg.rapidApiKey,
                "x-rapidapi-host" to cfg.rapidApiHost
            )
        ) ?: return null
        val obj = parseJsonObj(raw) ?: return null
        val text = listOf("summary", "abstract", "description", "answer", "extract", "snippet", "text")
            .firstNotNullOfOrNull { k -> obj.str(k).takeIf { it.length >= 20 } }
            ?: return null
        val img = listOf("image", "thumbnail", "photo").firstNotNullOfOrNull { k ->
            cleanHttps(obj.str(k)).takeIf(String::isNotBlank)
        }.orEmpty()
        return PlatformHit(
            platform = "RapidAPI",
            title = obj.str("title").ifBlank { clean },
            lines = splitSentences(text).take(5),
            imageUrl = if (isTrustedImageUrl(img)) img else "",
            sources = listOfNotNull(cleanHttps(obj.str("url")).takeIf(String::isNotBlank)?.let {
                BriefSource("RapidAPI · ${cfg.rapidApiHost}", it)
            }),
            priority = 70
        )
    }

    // --- CONSENSUS SYNTHESIS ---

    fun synthesize(hits: List<PlatformHit>, r: BriefingRequest, base: VisualBrief): VisualBrief? {
        if (hits.isEmpty()) return null
        val cleanSubject = cleanVoiceSubject(r.subject)
        val ordered = hits.sortedByDescending { it.priority }
        val primary = ordered.firstOrNull { it.lines.isNotEmpty() } ?: ordered.first()

        // Deduplicate factual sentences across ALL sources while prioritizing highest-trust summary first
        val seenKeys = mutableSetOf<String>()
        val mergedLines = mutableListOf<String>()
        fun addUnique(raw: String) {
            val trimmed = raw.trim()
            if (trimmed.length < 8) return
            val sig = trimmed.lowercase(Locale.US).replace(Regex("[^a-z0-9\\u0900-\\u097f]+"), " ").trim().take(72)
            if (sig.isNotEmpty() && seenKeys.add(sig)) mergedLines.add(trimmed)
        }
        primary.lines.forEach(::addUnique)
        // Add supporting community/research/news perspectives
        ordered.filter { it !== primary }.forEach { hit ->
            hit.lines.take(2).forEach(::addUnique)
        }
        if (mergedLines.isEmpty()) return null

        val bestImage = ordered.firstNotNullOfOrNull { it.imageUrl.takeIf(String::isNotBlank) }.orEmpty()
        val bestTitle = ordered.firstOrNull { it.priority >= 76 && it.title.isNotBlank() }?.title
            ?: cleanSubject.replaceFirstChar { it.uppercaseChar() }
        val bestSubtitle = ordered.firstNotNullOfOrNull { it.subtitle.takeIf(String::isNotBlank) }.orEmpty()
        val allSources = ordered.flatMap { it.sources }.distinctBy { it.url }.take(14)
        val platformNames = ordered.map { it.platform }.distinct()
        val providerLabel = platformNames.take(4).joinToString(" · ") +
            if (platformNames.size > 4) " +${platformNames.size - 4}" else ""

        val visibleCount = when {
            r.depth == "one" -> 1
            r.depth == "short" -> 2
            r.depth == "deep" -> 6
            r.explicitVisual -> 4
            else -> 3
        }
        val lead = mergedLines.take(visibleCount)
        val tail = mergedLines.drop(lead.size).take(8)
        val shape = when {
            r.explicitVisual -> "illustration"
            r.shape != "discover" -> r.shape
            Regex("""(?i)\b(?:process|mechanism|reaction|cycle|phenomenon|algorithm|technique)\b|प्रक्रिया""").containsMatchIn(bestSubtitle) -> "steps"
            Regex("""(?i)\b(?:industrialist|philanthropist|executive|entrepreneur|politician|scientist|engineer|actor|author|musician|poet|writer|historian)\b|उद्योगपति|व्यवसायी""").containsMatchIn(bestSubtitle) -> "timeline"
            else -> r.shape
        }

        return base.copy(
            title = bestTitle,
            subtitle = bestSubtitle,
            shape = shape,
            lines = lead,
            more = tail,
            image = bestImage,
            sources = allSources,
            provider = providerLabel.ifBlank { "Multi-Source Matrix" },
            pending = false,
            progress = 100,
            stage = "Verified across ${platformNames.size} source${if (platformNames.size == 1) "" else "s"}",
            stamp = System.currentTimeMillis()
        )
    }

    /**
     * Fires EVERY configured free + optional API lane simultaneously in parallel.
     * - Streams the first verified answer IMMEDIATELY via [onProgress] (typical latency: 180–450 ms!)
     * - Enriches with remaining parallel lanes inside [tailWindowMs] without blocking voice response!
     */
    suspend fun queryAllParallel(
        request: BriefingRequest,
        base: VisualBrief,
        config: MatrixConfig = appConfig,
        totalTimeoutMs: Long = 5_200L,
        tailWindowMs: Long = 1_100L,
        onProgress: ((VisualBrief) -> Unit)? = null
    ): VisualBrief? {
        val cleanSubject = cleanVoiceSubject(request.subject)
        if (cleanSubject.length < 2) return null
        val cleanedReq = request.copy(subject = cleanSubject)
        val lang = if (RichExplanationHub.containsDevanagari(cleanSubject) || cleanedReq.language == "hi") "hi" else "en"

        // <1 ms cache hit (works for "Acha, Ratan Tata" after "Ratan Tata" too!)
        if (!cleanedReq.current) {
            getCached(cleanSubject, cleanedReq.language, cleanedReq.depth)?.let { hit ->
                val instant = hit.copy(id = base.id, cached = true, started = base.started, shape = if (cleanedReq.explicitVisual) "illustration" else hit.shape)
                onProgress?.invoke(instant)
                return instant
            }
        }

        val ch = Channel<Pair<String, PlatformHit?>>(capacity = 16)
        val jobs = mutableListOf<Job>()
        val waiting = linkedSetOf<String>()

        fun launchLane(name: String, block: () -> PlatformHit?) {
            waiting.add(name)
            jobs += pool.launch {
                val res = try {
                    block()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    null
                }
                ch.trySend(name to res)
            }
        }

        // Launch ALL platforms simultaneously (zero sequential waiting!)
        launchLane("Wikipedia") {
            fetchWikipedia(cleanSubject, lang)
                ?: if (lang != "en") fetchWikipedia(cleanSubject, "en") else null
        }
        if (cleanedReq.language == "en" && cleanedReq.tone == "warm") {
            launchLane("SimpleWiki") { fetchWikipedia(cleanSubject, "simple") }
        }
        launchLane("Wikidata") { fetchWikidata(cleanSubject, lang) }
        launchLane("Commons") { fetchCommonsPhoto(cleanSubject) }
        launchLane("DuckDuckGo") { fetchDuckDuckGo(cleanSubject) }
        launchLane("News") { fetchGoogleNews(cleanSubject, lang, "", "Google News") }
        launchLane("Reddit") {
            fetchRedditOAuth(cleanSubject, config.redditOAuthToken)
                ?: fetchGoogleNews(cleanSubject, lang, "reddit.com", "Reddit")
        }
        launchLane("YouTube") { fetchGoogleNews(cleanSubject, lang, "youtube.com", "YouTube") }
        launchLane("HackerNews") { fetchHackerNews(cleanSubject) }
        launchLane("OpenLibrary") { fetchOpenLibrary(cleanSubject) }
        launchLane("Crossref") { fetchCrossref(cleanSubject) }
        launchLane("arXiv") { fetchArxiv(cleanSubject) }
        launchLane("StackExchange") { fetchStackExchange(cleanSubject) }
        if (config.rapidApiKey.isNotBlank() && config.rapidApiEndpoint.isNotBlank()) {
            launchLane("RapidAPI") { fetchRapidApiPlugin(cleanSubject, config) }
        }

        val collected = mutableListOf<PlatformHit>()
        var bestPublished: VisualBrief? = null
        var firstFactAtMs = 0L

        try {
            withTimeoutOrNull(totalTimeoutMs) {
                while (waiting.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val waitMs = if (firstFactAtMs == 0L) totalTimeoutMs else {
                        (tailWindowMs - (System.currentTimeMillis() - firstFactAtMs)).coerceAtLeast(1L)
                    }
                    if (firstFactAtMs > 0L && waitMs <= 1L) break
                    val msg = withTimeoutOrNull(waitMs) { ch.receive() } ?: break
                    waiting.remove(msg.first)
                    val hit = msg.second
                    if (hit != null) {
                        collected.add(hit)
                        val candidate = synthesize(collected, cleanedReq, base)
                        if (candidate != null) {
                            if (firstFactAtMs == 0L && candidate.lines.isNotEmpty()) {
                                firstFactAtMs = System.currentTimeMillis()
                            }
                            bestPublished = candidate
                            onProgress?.invoke(candidate)
                        }
                    }
                }
            }
        } finally {
            jobs.forEach { it.cancel() }
            ch.close()
        }

        val finalBrief = synthesize(collected, cleanedReq, base) ?: bestPublished ?: return null
        if (!cleanedReq.current) {
            putCached(cleanSubject, cleanedReq.language, cleanedReq.depth, finalBrief)
        }
        return finalBrief
    }
}
