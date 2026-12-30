package ai.skydive.agent

import ai.skydive.agent.brain.*
import ai.skydive.agent.core.JarvisPolicy
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class LiveFeedsTest {
    @Test fun normalFarewellsEndTheSession() {
        listOf("Jarvis ko off kar do","जार्विस को बंद कर दो","Good night Jarvis","चलो अब सोने चलते हैं",
            "Goodbye","अब बंद हो जाओ","बंद कर दो Jarvis को","sleep","shut down").forEach {
            assertTrue(it,JarvisPolicy.exits(it))
        }
        listOf("send good night to Raj","don't quit","Jarvis close WhatsApp","sleep timer","phone बंद कर दो",
            "How do I shut down Jarvis?").forEach { assertFalse(it,JarvisPolicy.exits(it)) }
    }
    @Test fun freshSearchIsNeverAnArticle() {
        listOf("What's trending on Instagram today?", "आज की ताजा खबर बताओ","latest news","YouTube trending ideas",
            "Reddit trends", "Twitter trending topics").forEach {
            val r = requireNotNull(BriefingRequest.parse(it)) { it }
            assertTrue(it,r.headlines && r.current && !r.canUseArticle)
        }
        assertNull(BriefingRequest.parse("latest news about my messages"))
        assertFalse(LiveHeadlines.requested("send trending news to Yura"))
    }
    @Test fun feedAgeAndUrls() {
        val now=Instant.parse("2026-12-26T18:00:00Z").toEpochMilli()
        fun entry(date:String,link:String)="<item><title>Fresh</title><pubDate>$date</pubDate><link>$link</link></item>"
        val fresh="Sat, 26 Dec 2026 17:59:00 GMT"
        val xml="<rss>"+entry(fresh,"https://news.google.com/a")+entry(fresh,"javascript:bad")+
            entry("Thu, 24 Dec 2026 17:59:00 GMT","https://example.org")+"</rss>"
        assertEquals("https://news.google.com/a", LiveHeadlines.parse(xml,false,now).single().url)
        assertTrue(runCatching { LiveHeadlines.parse("<!DOCTYPE rss><rss/>",false,now) }.isFailure)
    }
    @Test fun socialResultsNeedPublicLinks() {
        val base=VisualBrief("id","news","steps","warm","normal","en")
        assertNull(VisualKnowledge.socialResult("""[{"label":"X","title":"Fake","url":"https://example.org"}]""",base))
        val out=VisualKnowledge.socialResult("""[{"label":"YouTube · Google News","title":"New","url":"https://news.google.com/a"}]""",base)
        assertEquals("Google News",out?.provider)
    }
}
