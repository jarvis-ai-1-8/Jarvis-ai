package ai.skydive.agent

import ai.skydive.agent.brain.BriefSource
import ai.skydive.agent.brain.BriefingRequest
import ai.skydive.agent.brain.GeminiModelDiscovery
import ai.skydive.agent.brain.ParallelKnowledgeMatrix
import ai.skydive.agent.brain.RichExplanationHub
import ai.skydive.agent.brain.VisualBrief
import ai.skydive.agent.brain.VisualKnowledge
import ai.skydive.agent.voice.GeminiLiveTranscribeClient
import ai.skydive.agent.voice.JarvisLiveAudioEngine
import ai.skydive.agent.voice.LiveVoiceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParallelKnowledgeMatrixTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun cleansNoisyVoiceFillersAcrossEnglishHinglishAndHindi() {
        assertEquals("Ratan Tata", ParallelKnowledgeMatrix.cleanVoiceSubject("Acha, Ratan Tata"))
        assertEquals(
            "Ratan Tata",
            ParallelKnowledgeMatrix.cleanVoiceSubject("Achha, could you explain to me about Ratan Tata visually?")
        )
        assertEquals(
            "Ratan Tata",
            ParallelKnowledgeMatrix.cleanVoiceSubject("Arey bhai suno, Ratan Tata ke baare mein batao please")
        )
        assertEquals(
            "रतन टाटा",
            ParallelKnowledgeMatrix.cleanVoiceSubject("अच्छा रतन टाटा के बारे में बताओ")
        )
        assertEquals(
            "quantum computing",
            ParallelKnowledgeMatrix.cleanVoiceSubject("Hmm, um, quantum computing please")
        )
    }

    @Test
    fun briefingRequestParsesFillerPrefixedVisualQueriesCleanly() {
        val req1 = requireNotNull(
            BriefingRequest.parse("Acha, could you explain to me about Ratan Tata visually?")
        )
        assertEquals("Ratan Tata", req1.subject)
        assertTrue(req1.explicitVisual)

        val req2 = requireNotNull(BriefingRequest.parse("Acha, Ratan Tata visually"))
        assertEquals("Ratan Tata", req2.subject)
        assertTrue(req2.explicitVisual)
    }

    @Test
    fun relevanceMatchesCleanedSubjectAndRejectsLataMangeshkar() {
        assertTrue(RichExplanationHub.isTitleRelevantToTopic("Acha, Ratan Tata", "Ratan Tata"))
        assertFalse(RichExplanationHub.isTitleRelevantToTopic("Acha, Ratan Tata", "Lata Mangeshkar"))
    }

    @Test
    fun imageAllowlistBlocksSpoofedDomainsAndSvg() {
        assertTrue(ParallelKnowledgeMatrix.isTrustedImageUrl("https://upload.wikimedia.org/wikipedia/commons/thumb/1/12/Ratan_Tata.jpg/800px-Ratan_Tata.jpg"))
        assertTrue(ParallelKnowledgeMatrix.isTrustedImageUrl("https://thumb.wikimedia.org/wikipedia/commons/thumb/1/12/Ratan_Tata.jpg"))
        assertTrue(ParallelKnowledgeMatrix.isTrustedImageUrl("https://covers.openlibrary.org/b/id/12345-M.jpg"))
        assertTrue(ParallelKnowledgeMatrix.isTrustedImageUrl("https://i.redd.it/example123.jpg"))
        assertFalse(ParallelKnowledgeMatrix.isTrustedImageUrl("https://upload.wikimedia.org.bad/image.jpg"))
        assertFalse(ParallelKnowledgeMatrix.isTrustedImageUrl("https://upload.wikimedia.org/wikipedia/commons/a/ab/Logo.svg"))
        assertFalse(ParallelKnowledgeMatrix.isTrustedImageUrl("https://upload.wikimedia.org/wikipedia/commons/a/ab/Flag_of_India.png"))
        assertFalse(ParallelKnowledgeMatrix.isTrustedImageUrl("http://upload.wikimedia.org/wikipedia/commons/a/ab/Ratan.jpg"))
        assertTrue(VisualKnowledge.imageUrl("https://covers.openlibrary.org/b/id/12345-M.jpg").isNotBlank())
        assertTrue(VisualKnowledge.imageUrl("https://upload.wikimedia.org.bad/image").isBlank())
    }

    @Test
    fun synthesizeMergesDeduplicatesAndSelectsBestImage() {
        val req = requireNotNull(BriefingRequest.parse("Explain Ratan Tata visually"))
        val base = VisualBrief("b1", req.subject, "illustration", req.tone, req.depth, req.language, pending = true)
        val hits = listOf(
            ParallelKnowledgeMatrix.PlatformHit(
                platform = "DuckDuckGo",
                title = "Ratan Tata",
                lines = listOf(
                    "Ratan Naval Tata was an Indian industrialist and philanthropist.",
                    "He led Tata Sons from 1991 to 2012."
                ),
                sources = listOf(BriefSource("DuckDuckGo · Ratan Tata", "https://duckduckgo.com/?q=Ratan+Tata")),
                priority = 88
            ),
            ParallelKnowledgeMatrix.PlatformHit(
                platform = "Wikipedia",
                title = "Ratan Tata",
                subtitle = "Indian industrialist and philanthropist",
                lines = listOf(
                    "Ratan Naval Tata was an Indian industrialist and philanthropist.",
                    "He chaired Tata Group and oversaw global acquisitions including Jaguar Land Rover."
                ),
                imageUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/1/12/Ratan_Tata.jpg/800px-Ratan_Tata.jpg",
                sources = listOf(BriefSource("Wikipedia · Ratan Tata", "https://en.wikipedia.org/wiki/Ratan_Tata")),
                priority = 100
            ),
            ParallelKnowledgeMatrix.PlatformHit(
                platform = "Reddit",
                title = "Ratan Tata",
                lines = listOf("r/india — Remembering Ratan Tata's engineering legacy."),
                sources = listOf(BriefSource("Reddit · r/india", "https://news.google.com/rss/articles/sample")),
                priority = 62
            ),
            ParallelKnowledgeMatrix.PlatformHit(
                platform = "OpenLibrary",
                title = "Ratan Tata",
                lines = listOf("Book: Ratan Tata: A Life by Thomas Mathew (2024)."),
                sources = listOf(BriefSource("OpenLibrary · Ratan Tata", "https://openlibrary.org/works/OL1W")),
                priority = 48
            ),
            ParallelKnowledgeMatrix.PlatformHit(
                platform = "Hacker News",
                title = "Ratan Tata",
                lines = listOf("HN discussion (400 pts): Remembering Ratan Tata"),
                sources = listOf(BriefSource("Hacker News · Ratan Tata", "https://news.ycombinator.com/item?id=1")),
                priority = 52
            )
        )

        val out = requireNotNull(ParallelKnowledgeMatrix.synthesize(hits, req, base))
        assertEquals("Ratan Tata", out.title)
        assertTrue(out.image.contains("upload.wikimedia.org"))
        assertTrue(out.provider.contains("Wikipedia"))
        assertTrue(out.provider.contains("DuckDuckGo"))
        assertTrue(out.provider.contains("+1"))
        assertEquals(5, out.sources.size)
        assertFalse(out.pending)
        assertEquals(100, out.progress)
        // Verify duplicate sentence across Wikipedia and DuckDuckGo was collapsed
        val dupCount = (out.lines + out.more).count { it.contains("Indian industrialist and philanthropist") }
        assertEquals(1, dupCount)
    }

    @Test
    fun geminiLiveTranscribePacketsFollowOfficialSchema() {
        val setup = json.parseToJsonElement(
            GeminiLiveTranscribeClient.buildSetupJson(
                languageCodes = emptyList(),
                customVocabulary = listOf("Ratan Tata", "Ratan Tata", "JARVIS AI", "  ")
            )
        ).jsonObject["setup"]!!.jsonObject
        assertEquals("models/gemini-3.5-transcribe-live", setup["model"]!!.jsonPrimitive.content)
        val genCfg = setup["generationConfig"]!!.jsonObject
        assertEquals("TEXT", genCfg["responseModalities"]!!.jsonArray.first().jsonPrimitive.content)
        val tr = setup["inputAudioTranscription"]!!.jsonObject
        assertEquals(0, tr["languageCodes"]!!.jsonArray.size)
        val vocab = tr["customVocabulary"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("Ratan Tata", "JARVIS AI"), vocab)

        val end = json.parseToJsonElement(GeminiLiveTranscribeClient.buildEndPacket()).jsonObject
        assertEquals(true, end["realtimeInput"]!!.jsonObject["audioStreamEnd"]!!.jsonPrimitive.booleanOrNull)
    }

    @Test
    fun liveDiscoveryAndAudioSetupPrioritizeNewOfficialModels() {
        val catalog = GeminiModelDiscovery.parse(
            """{"models":[
              {"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]},
              {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]},
              {"name":"models/gemini-4-hydrogen","supportedGenerationMethods":["generateContent"]},
              {"name":"models/gemini-3.1-flash-live-preview","supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-3.5-transcribe-live","supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-3.8-live-extended-thinking","supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-3.8-live","supportedGenerationMethods":["bidiGenerateContent"]}
            ]}"""
        )
        assertEquals(
            listOf("gemini-3.8-live", "gemini-3.8-live-extended-thinking", "gemini-3.5-transcribe-live", "gemini-3.1-flash-live-preview"),
            catalog.live
        )
        assertEquals("gemini-4-hydrogen", catalog.search.first())

        val liveSetup = json.parseToJsonElement(
            JarvisLiveAudioEngine.buildLiveSetupJson(
                model = "gemini-3.8-live",
                systemPrompt = "Test",
                voiceName = "Puck",
                voiceMode = LiveVoiceMode.GEMINI_NATIVE_AUDIO,
                toolsPayload = kotlinx.serialization.json.JsonArray(emptyList())
            )
        ).jsonObject["setup"]!!.jsonObject
        val vocab = liveSetup["inputAudioTranscription"]!!.jsonObject["customVocabulary"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertTrue(vocab.contains("Ratan Tata"))
        assertTrue(vocab.contains("Wikipedia"))
        assertTrue(vocab.contains("Reddit"))
    }
}
