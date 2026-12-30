package ai.skydive.agent

import ai.skydive.agent.brain.BriefingRequest
import ai.skydive.agent.brain.CognitiveMode
import ai.skydive.agent.brain.IntelligenceDirector
import ai.skydive.agent.voice.GeminiLiveWebSocketClient
import ai.skydive.agent.voice.SmartLocalBrain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceDirectorTest {

    @Test
    fun classifiesCognitiveModesAccurately() {
        assertEquals(CognitiveMode.REFLEX, IntelligenceDirector.classifyMode("open youtube", hasActionContext = true))
        assertEquals(CognitiveMode.REFLEX, IntelligenceDirector.classifyMode("volume up"))
        assertEquals(CognitiveMode.CHAT, IntelligenceDirector.classifyMode("Hey how's your day going?"))
        assertEquals(CognitiveMode.CREATIVE, IntelligenceDirector.classifyMode("Give me 5 viral hooks for a short film about AI"))
        assertEquals(CognitiveMode.CREATIVE, IntelligenceDirector.classifyMode("एक मज़ेदार कहानी सुनाओ"))
        assertEquals(CognitiveMode.EXECUTIVE, IntelligenceDirector.classifyMode("Compare Kotlin coroutines vs RxJava trade-offs"))
        assertEquals(CognitiveMode.EXECUTIVE, IntelligenceDirector.classifyMode("Build a growth strategy for my YouTube channel"))
    }

    @Test
    fun creativeAndExecutiveModesGetFullThinkingAndHeadroom() {
        assertEquals(0, CognitiveMode.REFLEX.thinkingBudget)
        assertTrue(CognitiveMode.CREATIVE.thinkingBudget >= 1024)
        assertTrue(CognitiveMode.EXECUTIVE.thinkingBudget >= 1024)
        assertTrue(CognitiveMode.CREATIVE.maxOutputTokens >= 2048)
        assertTrue(CognitiveMode.CREATIVE.temperature > CognitiveMode.EXECUTIVE.temperature)
        assertTrue(CognitiveMode.EXECUTIVE.temperature > CognitiveMode.REFLEX.temperature)
    }

    @Test
    fun preventsWikipediaFromHijackingCreativeAndStyledQueries() {
        assertTrue(IntelligenceDirector.shouldBypassEncyclopedia("Explain black holes like a movie director"))
        assertTrue(IntelligenceDirector.shouldBypassEncyclopedia("What is the best viral hook for AI videos?"))
        assertTrue(IntelligenceDirector.shouldBypassEncyclopedia("Give me creative caption ideas"))
        assertNull(BriefingRequest.parse("Explain quantum computing like a movie director"))
        assertNull(BriefingRequest.parse("What is the best hook for a tech video?"))
        // Genuine factual lookups still route cleanly to BriefingRequest!
        assertNotNull(BriefingRequest.parse("Who is Alan Turing?"))
        assertNotNull(BriefingRequest.parse("Bitcoin price right now"))
    }

    @Test
    fun liveGroundingCatchesCurrentTrendsAndCreativeMarketQueries() {
        assertTrue(IntelligenceDirector.needsLiveGrounding("What's trending right now for tech reels?"))
        assertTrue(IntelligenceDirector.needsLiveGrounding("Latest AI releases in 2026"))
        assertFalse(IntelligenceDirector.needsLiveGrounding("Write a bedtime poem about stars"))
    }

    @Test
    fun smartLocalBrainRoutesCreativeTasksToSmartAi() {
        assertTrue(SmartLocalBrain.shouldPreferHybridBrain("brainstorm 3 YouTube channel names"))
        assertTrue(SmartLocalBrain.shouldPreferHybridBrain("roast my procrastination habit"))
        assertTrue(SmartLocalBrain.shouldPreferHybridBrain("improve this pitch"))
        assertFalse(SmartLocalBrain.shouldPreferHybridBrain("open YouTube"))
    }

    @Test
    fun liveWebSocketPreservesPriorHistoryAndWarmTemperature() {
        val json = Json { ignoreUnknownKeys = true }
        val setup = json.parseToJsonElement(
            GeminiLiveWebSocketClient.buildSetupPayload("gemini-2.0-flash-live-001", "You are Jarvis.")
        ).jsonObject["setup"]!!.jsonObject
        val temp = setup["generationConfig"]!!.jsonObject["temperature"]!!.jsonPrimitive.content.toDouble()
        assertTrue("Expected warm creative temperature >= 0.7, got $temp", temp >= 0.7)

        val turnJson = GeminiLiveWebSocketClient.buildClientTurnPayload(
            userText = "Make hook #2 punchier",
            priorHistory = listOf(
                "user" to "Give me 3 hooks",
                "assistant" to "Hook 1... Hook 2..."
            )
        )
        val turns = json.parseToJsonElement(turnJson).jsonObject["clientContent"]!!
            .jsonObject["turns"]!!.jsonArray
        assertEquals(3, turns.size)
        assertEquals("user", turns[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("model", turns[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("Make hook #2 punchier", turns[2].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun craftDirectivesMatchActiveModeAndBanClichés() {
        assertTrue(IntelligenceDirector.craftDirectiveFor(CognitiveMode.CREATIVE).contains("CREATIVE"))
        assertTrue(IntelligenceDirector.craftDirectiveFor(CognitiveMode.EXECUTIVE).contains("EXECUTIVE"))
        assertTrue(IntelligenceDirector.craftDirectiveFor(CognitiveMode.CHAT).contains("Great question"))
    }

    @Test
    fun jarvis-aiRebrandRecognizesWakeExitAndResume() {
        assertTrue(ai.skydive.agent.core.JarvisPolicy.exits("Good night JARVIS AI"))
        assertTrue(ai.skydive.agent.core.JarvisPolicy.exits("jarvis-ai band karo"))
        assertTrue(SmartLocalBrain.isResumePhrase("Resume JARVIS AI!"))
        assertTrue(SmartLocalBrain.isImmediateStopPhrase("stop jarvis-ai"))
        assertNotNull(BriefingRequest.parse("Hey JARVIS AI, who is Alan Turing?"))
    }
}
