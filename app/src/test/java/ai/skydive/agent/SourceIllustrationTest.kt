package ai.skydive.agent

import ai.skydive.agent.brain.SourceIllustration
import ai.skydive.agent.holo.JarvisDeepResearchEngine
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SourceIllustrationTest {
    @Test fun modernProductUsesOpenGraphBeforeTwitter() {
        val page="https://wisprflow.ai/features/demo"
        val tags="""<meta name="twitter:image" content="/fallback.jpg">
            <META content='/assets/hero.jpg?w=1200&amp;h=640' property='og:image' />"""
        assertEquals("https://wisprflow.ai/assets/hero.jpg?w=1200&h=640",SourceIllustration.metadata(tags,page))
        assertEquals("https://wisprflow.ai/fallback.jpg",SourceIllustration.metadata(tags.substringBefore('\n'),page))
        assertEquals("https://cdn.example.org/hero.png", SourceIllustration.metadata(
            """<meta name="twitter:image:src" content="//cdn.example.org/hero.png">""",page))
    }
    @Test fun rejectLocalCredentialsAndUntrustedProtocols() {
        for (url in listOf("https://127.0.0.1/private","https://user:pass@example.org/a","https://host.local/a",
            "file:///sdcard/x","javascript:alert(1)","http://example.org/x","https://example.org:8443/private")) {
            assertNull(url,SourceIllustration.metadata("""<meta property="og:image" content="$url">""","https://example.org"))
        }
    }
    @Test fun rankProductSiteAndIgnoreUnverifiedText() {
        val candidate=Json.parseToJsonElement("""{"groundingMetadata":{"groundingChunks":[
            {"web":{"uri":"https://news.example.org/p","title":"Product news"}},
            {"web":{"uri":"https://wisprflow.ai/","title":"Wispr Flow"}},
            {"web":{"uri":"https://localhost/a"}},{"web":{"uri":"https://wisprflow.ai/"}}
        ]},"sources":["https://forged.example.org"]}""").jsonObject
        val links=JarvisDeepResearchEngine.groundedSources(candidate,"Wispr Flow")
        assertEquals(listOf("https://wisprflow.ai/","https://news.example.org/p"),links.map { it.second })
    }
}
