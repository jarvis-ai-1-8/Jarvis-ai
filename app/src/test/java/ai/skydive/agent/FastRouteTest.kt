package ai.skydive.agent

import ai.skydive.agent.brain.*
import ai.skydive.agent.core.BrainProviderType.*
import ai.skydive.agent.control.OneTaskModelOverride.*
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class FastRouteTest {
    @Test fun cloudOnlyWhenReady() {
        assertTrue(FastRoute.preferNetwork(AUTO,GEMINI_FREE,true,true))
        assertTrue(FastRoute.preferNetwork(AUTO,GROQ_FREE,true,true))
        assertFalse(FastRoute.preferNetwork(AUTO,GEMINI_FREE,false,true))
        assertFalse(FastRoute.preferNetwork(AUTO,GEMINI_FREE,true,false))
        assertFalse(FastRoute.preferNetwork(AUTO,LOCAL_OPENAI,true,true))
        assertFalse(FastRoute.preferNetwork(QWEN_LOCAL,GEMINI_FREE,true,true))
    }
    @Test fun currentPublicQueries() {
        for (q in listOf("Bitcoin price right now","Weather in Kathmandu today","आज सोने का भाव","आज का मौसम","live cricket score")) {
            val request=requireNotNull(BriefingRequest.parse(q)) { q }
            assertTrue(q, request.current && !request.canUseArticle)
        }
        for (q in listOf("open weather","show my battery now","generate a photo","click live score","send the weather to Raj","weather near me"))
            assertFalse(q,FastRoute.liveFact(q))
    }
    @Test fun noAccidentalSubstringSearch() {
        assertFalse(RealtimeKnowledgeEngine.needsRealtimeWebSearch("generate a bedtime story"))
        assertFalse(RealtimeKnowledgeEngine.needsRealtimeWebSearch("I know that"))
        assertTrue(RealtimeKnowledgeEngine.needsRealtimeWebSearch("gold rate"))
    }
    @Test fun fastReplyDoesNotJoinBlockedWorker() = runBlocking {
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val result=RealtimeKnowledgeEngine.firstUsable(2500L,
                { blocked.countDown(); release.await(4,TimeUnit.SECONDS); null },
                { blocked.await(1,TimeUnit.SECONDS); RealtimeSearchResult(true,"fast","ok") })
            assertEquals("fast",result?.source)
            assertEquals(1L,release.count)
        } finally { release.countDown() }
    }
    @Test fun failureDoesNotWin() = runBlocking {
        val r=RealtimeKnowledgeEngine.firstUsable(1000L,{error("offline")},{RealtimeSearchResult(true,"feed","fresh")})
        assertEquals("feed",r?.source)
        assertNull(RealtimeKnowledgeEngine.firstUsable(1000L,{null},{RealtimeSearchResult(false,"offline","no")}))
    }
}
