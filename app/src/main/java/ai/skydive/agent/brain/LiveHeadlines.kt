package ai.skydive.agent.brain

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** Personal RSS reader using the AntiGem trending-topic-research feeds. */
internal object LiveHeadlines {
    fun platform(text:String) = Regex("""(?i)\b(?:instagram|facebook|youtube|twitter|reddit|x)\b|इंस्टाग्राम|फेसबुक|यूट्यूब|ट्विटर""").containsMatchIn(text)
    private val intent = Regex("""(?i)\b(?:news|headlines?|trending|trends?|viral (?:ideas?|topics?)|khabar|samachar)\b|समाचार|खबर|ख़बर|न्यूज़?|ट्रेंडिंग""")
    private val action = Regex("""(?i)\b(?:open|click|send|share|post|call|delete|download|play|close|message|write|create|generate|reply|forward|remind|read my)\b|भेज|खोल|क्लिक|लिख|डिलीट""")
    fun requested(text: String) = intent.containsMatchIn(text) && !action.containsMatchIn(text) &&
        !Regex("""(?i)^(?:what is a trend|define trend|explain trends?|what is news|explain the news industry)[?.!]*$""").matches(text)
    fun trends(text: String) = Regex("""(?i)\b(?:trending|trends?|viral (?:ideas?|topics?))\b|ट्रेंडिंग""").containsMatchIn(text)
    fun address(r: BriefingRequest, trend: Boolean): String {
        val region = when {
            Regex("""(?i)\b(?:nepal|kathmandu)\b|नेपाल|काठमाडौं""").containsMatchIn(r.question) -> "NP"
            Regex("""(?i)\b(?:india|bharat)\b|भारत""").containsMatchIn(r.question) -> "IN"
            Regex("""(?i)\b(?:usa|united states)\b""").containsMatchIn(r.question) -> "US"
            else -> Locale.getDefault().country.takeIf { it in setOf("NP","IN","US","GB","AU","CA") } ?: "IN"
        }
        if (trend) return "https://trends.google.com/trending/rss?geo=$region"
        val lang = if (r.hindi && region == "IN") "hi" else "en"
        val cleaned = r.question.replace(intent," ").replace(Regex("""(?i)\b(?:what['’]?s|what|is|are|the|about|in|on|for|show|tell|me|today|current|latest|now|right|top|explain|visually|breaking|give|please|jarvis|ka|ki|aaj|kya|hai|batao)\b|अभी|आज|ताजा|ताज़ा|क्या|की|है|बताओ|सुनाओ|चल रहा|चल रही|लेटेस्ट|[?!.।]""")," ").trim().replace(Regex("\\s+")," ")
        val topic = cleaned.replace(Regex("""(?i)\b(?:topics?|ideas?|viral|trends?|par)\b"""), " ").trim()
        val path = if (topic.isBlank()) "?" else "/search?q=" + URLEncoder.encode("$topic when:1d","UTF-8") + "&"
        return "https://news.google.com/rss${path}hl=$lang-$region&gl=$region&ceid=$region:$lang"
    }
    data class Item(val title:String, val url:String, val time:Long)
    fun parse(xml: String, trend: Boolean, now: Long): List<Item> {
        require(xml.length <= 1500000 && !xml.contains("<!DOCTYPE",true) && !xml.contains("<!ENTITY",true))
        val doc = DocumentBuilderFactory.newInstance().apply { isExpandEntityReferences=false }
            .newDocumentBuilder().parse(xml.byteInputStream())
        val items = doc.getElementsByTagName("item")
        return (0 until minOf(items.length,120)).mapNotNull { i ->
            val entry = items.item(i) as org.w3c.dom.Element
            fun field(key:String) = entry.getElementsByTagName(key).item(0)?.textContent.orEmpty().trim()
            val stamp = runCatching { ZonedDateTime.parse(field("pubDate"), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull() ?: return@mapNotNull null
            if (now-stamp !in 0L..86400000L) return@mapNotNull null
            val link = if (trend) field("ht:news_item_url") else field("link")
            val uri = runCatching { URI(link) }.getOrNull() ?: return@mapNotNull null
            val title = field("title")
            if (uri.scheme!="https" || uri.host==null || uri.userInfo!=null || title.isBlank() || link.length>4096) return@mapNotNull null
            Item(title.take(220),link,stamp)
        }.sortedByDescending { it.time }.distinctBy { it.title.lowercase().substringBefore(" - ") }.distinctBy { it.url }
    }
    fun read(r:BriefingRequest, base:VisualBrief, trend:Boolean):VisualBrief? {
        val url = address(r,trend)
        val conn = URL(url).openConnection() as HttpURLConnection
        val xml = try {
            conn.connectTimeout=3200
            conn.readTimeout=4000
            conn.instanceFollowRedirects=false
            conn.useCaches=false
            if (conn.responseCode!=200) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buf=CharArray(8192)
                buildString { while(true) {
                    val n=reader.read(buf)
                    if(n<0) break
                    require(length+n<=1500000)
                    append(buf,0,n)
                } }
            }
        } finally { conn.disconnect() }
        val now=System.currentTimeMillis()
        val rows=parse(xml,trend,now).take(r.count)
        if(rows.isEmpty()) return null
        val source=if(trend) "Google Trends · "+url.substringAfter("geo=") else "Google News"
        val clock=java.text.SimpleDateFormat("MMM d, HH:mm",Locale.getDefault())
        return base.copy(title=source,shape="headlines",lines=rows.map { it.title },
            sources=rows.map { BriefSource(clock.format(java.util.Date(it.time))+" · "+it.title,it.url) },
            provider=source,pending=false,stamp=now)
    }
}
