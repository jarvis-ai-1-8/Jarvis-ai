package ai.skydive.agent

import ai.skydive.agent.brain.GeminiModelDiscovery as Discovery
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.Executors

class GeminiDiscoveryTest {
    @Test fun onlyAdvertisedCapabilitiesAndKnownPreferences() {
        val models = Discovery.parse("""{"models":[
          {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["countTokens"]},
          {"name":"models/gemini-2.5-flash-lite","supportedGenerationMethods":["generateContent"]},
          {"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]},
          {"name":"models/gemini-live-1","supportedGenerationMethods":["bidiGenerateContent"]},
          {"name":"models/gemini-next-native-audio","supportedGenerationMethods":["bidiGenerateContent"]},
          {"name":"models/gemini-2.5-flash-image","supportedGenerationMethods":["generateContent"]},
          {"name":"models/gemini-preview-tts","supportedGenerationMethods":["generateContent"]},
          {"name":"models/gemini-x/other","supportedGenerationMethods":["generateContent"]},
          {"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}
        ]}""")
        assertEquals(listOf("gemini-2.5-flash","gemini-2.5-flash-lite"),models.search)
        assertEquals(listOf("gemini-live-1","gemini-next-native-audio"),models.live)
        assertEquals("gemini-preview-tts",models.tts.single())
        assertEquals("gemini-2.5-flash-image",models.image.single())
        assertTrue(Discovery.parse("{}").search.isEmpty())
    }

    @Test fun concurrentFirstUseAndKeyIsolation() {
        val key = "synthetic-"+System.nanoTime()
        val loads = AtomicInteger()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = (1..10).map { pool.submit { Discovery.cached(key) { loads.incrementAndGet(); Discovery.parse("{}") } } }
            jobs.forEach { it.get() }
            assertEquals(1,loads.get())
            assertTrue(runCatching { Discovery.cached(key+"B") { error("offline") } }.isFailure)
            Discovery.cached(key+"B") { loads.incrementAndGet(); Discovery.parse("{}") }
            assertEquals(2,loads.get())
        } finally { pool.shutdownNow() }
    }
}
