package ai.skydive.agent

import ai.skydive.agent.brain.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AdaptiveBriefTest {
    @Test fun partialResultsStayBehindCompanion() {
        val result = base(parse("Explain photosynthesis visually"))
        assertFalse(result.copy(progress = 85, lines = listOf("Partial")).presentable)
        assertFalse(result.copy(pending = true).presentable)
        assertTrue(result.copy(pending = true, progress = 10, failed = true).presentable)
        assertTrue(result.presentable)
    }

    private fun parse(s:String) = requireNotNull(BriefingRequest.parse(s))
    private fun base(r: BriefingRequest) = VisualBrief("x", r.subject,r.shape,r.tone,r.depth,r.language)
    private fun obj(s:String) = Json.parseToJsonElement(s).jsonObject

    @Test fun publicQueriesKeepTheSubject() {
        assertEquals("Ratan Tata",parse("Who is Ratan Tata?").subject)
        assertEquals("Elon Musk",parse("Jarvis, who is Elon Musk in two lines?").subject)
        assertEquals("tiger",parse("Explain the tiger in detail").subject)
        assertEquals("Ratan Tata",parse("Ratan Tata kaun the?").subject)
        assertEquals("रतन टाटा",parse("मुझे रतन टाटा के बारे में विस्तार से बताओ").subject)
        assertEquals("hi",parse("रतन टाटा कौन थे?").language)
        assertEquals("ne",parse("रतन टाटा को हुन्?").language)
    }
    @Test fun noPersonalSearchOrPhoneActions() {
        for(s in listOf("open Instagram","Show me my screen", "what's my address?", "what is my pin code",
            "who is +977 9840000000", "explain my messages", "Explain his childhood")) assertNull(s,BriefingRequest.parse(s))
        assertNull(BriefingRequest.parse("Explain screen content","Ratan Tata"))
    }
    @Test fun respondingToIntent() {
        assertEquals("warm",parse("I'm confused, explain octopus hearts simply").tone)
        assertEquals("brief",parse("Explain stars in one line").shape)
        assertEquals("one",parse("Explain stars in one line").depth)
        assertEquals("technical",parse("Explain gravity in technical terms").tone)
        assertEquals("steps",parse("How does photosynthesis work?").shape)
        assertEquals("compare",parse("Compare tigers and lions").shape)
        assertEquals("discover",parse("Explain octopus").shape)
        assertEquals("deep",parse("मुझे रतन टाटा के बारे में विस्तार से बताओ").depth)
        assertTrue(parse("Who is the current CEO of Tesla?").current)
        assertEquals("Tiger",BriefingRequest.parse("make it simpler",last="Tiger")?.subject)
    }
    @Test fun factualFallbackRejectsBadMatches() {
        val r=parse("Who is Ratan Tata in one line?")
        fun result(raw:String) = VisualKnowledge.wikiResult(obj(raw),r,base(r),"en")
        assertNull(result("""{"title":"Ratan Tata","type":"disambiguation","extract":"Unrelated."}"""))
        assertNull(result("""{"title":"Unrelated","extract":"Unrelated."}"""))
        val b = result("""{"title":"Ratan Tata","extract":"One sentence. A second sentence.","thumbnail":{"source":"https://upload.wikimedia.org.bad/image"}}""")!!
        assertEquals("One sentence.",b.speech)
        assertTrue(b.image.isBlank())
        assertEquals("https://en.wikipedia.org/wiki/Ratan_Tata",b.sources.single().url)
        assertFalse(b.cached)
    }
    @Test fun searchRequiresEvidence() {
        val r=parse("What is the latest news about spaceflight?")
        val res=obj("""{"steps":[{"type":"google_search_result","result":[{"search_suggestions":"sample"}]},{"type":"model_output","content":[{"type":"text","text":"Example finding.","annotations":[{"type":"url_citation","title":"Sample","url":"https://example.org/sample"}]}]}]}""")
        val b=VisualKnowledge.searchResult(res,r,base(r))!!
        assertEquals("Google Search",b.provider)
        assertEquals("Sample",b.sources.single().title)
        assertEquals("sample",b.suggestions)
        assertNull(VisualKnowledge.searchResult(obj(res.toString().replace("https://example.org","javascript:")),r,base(r)))
        assertNull(VisualKnowledge.searchResult(obj(res.toString().replace("google_search_result","thought")),r,base(r)))
        val payload=obj(VisualKnowledge.searchPayload(r))
        assertEquals(false,payload["store"]?.jsonPrimitive?.boolean)
        assertTrue(payload["tools"].toString().contains("google_search"))
    }
    @Test fun enrichmentDoesNotReplaceNarration() {
        val r=parse("Who is Ratan Tata?")
        val first=base(r).copy(lines=listOf("First."),provider="Wikipedia")
        val next=base(r).copy(lines=listOf("Later."),provider="Google Search")
        val merged=VisualKnowledge.merge(first,next)
        assertEquals("First.",merged.speech)
        assertEquals("Later.",merged.more.single())
        assertTrue(VisualKnowledge.merge(first.copy(depth="one"),next).more.isEmpty())
    }

    @Test fun fastArticleRoutesRequireAnAnswerableQuestion() {
        val r = parse("Explain photosynthesis, short and sweet")
        assertEquals("photosynthesis",r.subject)
        assertEquals("warm",r.tone)
        assertEquals("short",r.depth)
        assertTrue(parse("How does photosynthesis work?").canUseArticle)
        assertFalse(parse("What is the current population of Nepal?").canUseArticle)
        assertFalse(parse("Why do tigers hunt?").canUseArticle)
        assertEquals("warm",parse("Explain tigers like I'm five").tone)
        assertEquals("technical",parse("Explain octopus in an AI style").tone)
        assertEquals("deep",BriefingRequest.parse("go deeper",last="Octopus")?.depth)
        assertNull(BriefingRequest.parse("What is the API key?"))
        assertNull(BriefingRequest.parse("What is the time?"))
    }

    @Test fun pairedSubjectsKeepBothSources() {
        val r = parse("Compare tigers and lions")
        assertEquals(listOf("tigers","lions"),r.comparison)
        assertTrue(r.canUseArticle)
        assertEquals(r.comparison,parse("tigers vs lions").comparison)
        assertTrue(parse("Compare the price of gold and silver today").comparison.isEmpty())
    }

    @Test fun crossLanguageLinksStayOnTheSameEntity() {
        val doc = obj("""{"entities":{"Q12":{"sitelinks":{"hiwiki":{"title":"शीर्षक"}}}}}""")
        assertEquals("शीर्षक",VisualKnowledge.localTitle(doc,"Q12","hi"))
        assertTrue(VisualKnowledge.localTitle(doc,"Q12","ne").isEmpty())
        assertTrue(VisualKnowledge.localTitle(doc,"Q13","hi").isEmpty())
    }

    @Test fun followUpsRecognizeProcessesAndKeepOneLineShort() {
        val doc=obj("""{"title":"Photosynthesis","description":"biological process that converts light into chemical energy","extract":"Photosynthesis is a process in which plants, algae and some kinds of bacteria capture energy from sunlight and transform it into chemical energy. Another fact."}""")
        fun follow(q:String):VisualBrief {
            val r=requireNotNull(BriefingRequest.parse(q,last="Photosynthesis"))
            return requireNotNull(VisualKnowledge.wikiResult(doc,r,base(r),"simple"))
        }
        val gentle=follow("Make it simpler")
        assertEquals("steps",gentle.shape)
        assertEquals("warm",gentle.tone)
        assertEquals("Simple English Wikipedia",gentle.provider)
        val short=follow("Explain it in one line")
        assertEquals("brief",short.shape)
        assertEquals("Biological process that converts light into chemical energy.",short.speech)
        assertTrue(short.more.isEmpty())
    }

    @Test fun photoPrefixDoesNotTurnAConceptIntoScreenAccess() {
        assertEquals("photosynthesis",parse("What is photosynthesis?").subject)
        assertEquals("photography",parse("What is photography?").subject)
        assertNull(BriefingRequest.parse("Explain is photo mein kya hai"))
        assertNull(BriefingRequest.parse("Explain this photo"))
    }

    @Test fun visualPhrasingAndProgress() {
        for (q in listOf("Explain visually photosynthesis", "Explain photosynthesis visually", "Give me a visual explanation of photosynthesis", "Visualize photosynthesis")) {
            val r = parse(q)
            assertTrue(q, r.explicitVisual)
            assertEquals(q, "photosynthesis", r.subject)
        }
        assertEquals("photosynthesis", parse("Explain visually how does photosynthesis work?").subject)
        assertNull(BriefingRequest.parse("Explain my messages visually"))
        assertEquals(listOf(10, 35, 60, 85), (0..3).map { VisualKnowledge.progress(it, 3) })
    }

    @Test fun explicitPresentationIsPreserved() {
        for (q in listOf("Explain photosynthesis in card style", "Explain photosynthesis as cards",
            "Explain photosynthesis visually in card style")) {
            val r = parse(q)
            assertTrue(q, r.explicitCards)
            assertFalse(q, r.explicitVisual)
            assertEquals(q, "photosynthesis", r.subject)
        }
        for (q in listOf("Visually explain photosynthesis", "Explain photosynthesis visually, not in card style")) {
            val r = parse(q)
            assertTrue(q, r.explicitVisual)
            assertEquals(q, "photosynthesis", r.subject)
        }
        assertNull(BriefingRequest.parse("Explain my messages in card style"))
        assertFalse(parse("Explain photosynthesis").explicitVisual)
        assertEquals("Photosynthesis", BriefingRequest.parse("Explain visually", last = "Photosynthesis")?.subject)
        assertEquals("Photosynthesis", BriefingRequest.parse("Explain in card style", last = "Photosynthesis")?.subject)
        assertNull(BriefingRequest.parse("Explain in card style"))
    }
    @Test fun spokenVisualRequestsKeepFormatAndSubject() {
        for (text in listOf("solar system ko visually samjhao", "solar system को विज़ुअली समझाओ",
            "solar system visually explain करो", "solar system with a diagram",
            "solar system visually samjhao, cards mein nahi", "solar system चित्र के साथ समझाओ")) {
            val result = parse(text)
            assertTrue(text, result.explicitVisual)
            assertFalse(text, result.explicitCards)
            assertEquals(text, "solar system", result.subject)
        }
        assertEquals("solar system", BriefingRequest.parse("isko visually samjhao", last = "solar system")?.subject)
        assertTrue(parse("solar system ko card style mein samjhao").explicitCards)
        assertFalse(BriefingRequest.wantsImage("Explain visual cortex"))
        assertFalse(BriefingRequest.wantsImage("Explain solar system without images"))
        assertFalse(BriefingRequest.wantsCards("Explain photosynthesis not as cards"))
        assertFalse(BriefingRequest.wantsCards("Explain photosynthesis without using flash cards"))
        assertTrue(BriefingRequest.wantsImage("Explain how an airplane flies visually"))
        assertFalse(BriefingRequest.wantsCards("Explain how an airplane flies visually"))
        assertNull(BriefingRequest.parse("meri screen ko visually samjhao"))
    }

    @Test fun brokenBridgeImagesAreRejectedBeforeDisplay() {
        val prefix = "data:image/jpeg;base64,"
        val bytes = ByteArray(160).apply {
            this[0] = -1; this[1] = 0xd8.toByte(); this[2] = -1
            this[lastIndex - 1] = -1; this[lastIndex] = 0xd9.toByte()
        }
        val response = prefix + java.util.Base64.getEncoder().encodeToString(bytes)
        assertEquals(response, VisualKnowledge.flowPicture(response))
        assertNull(VisualKnowledge.flowPicture(response.dropLast(8)))
        assertNull(VisualKnowledge.flowPicture(prefix + "/9j/" + "!".repeat(200)))
        assertNull(VisualKnowledge.flowPicture(null))
    }
}
