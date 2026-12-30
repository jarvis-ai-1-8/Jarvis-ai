package ai.skydive.agent

import ai.skydive.agent.voice.NaturalVoicePipeline
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendAudit24hTest {

    @Test
    fun cloudVoiceNeverDropsToRoboticLocalTtsOnTransientBlips() {
        // Explicit Cartesia or Gemini selection locks out robotic Android local TTS
        assertTrue(NaturalVoicePipeline.shouldSuppressLocalTts("cartesia", hasCartesiaKey = true, cartesiaEnabled = true, hasGeminiKey = false, geminiTtsEnabled = false))
        assertTrue(NaturalVoicePipeline.shouldSuppressLocalTts("cartesia", hasCartesiaKey = false, cartesiaEnabled = false, hasGeminiKey = false, geminiTtsEnabled = false))
        assertTrue(NaturalVoicePipeline.shouldSuppressLocalTts("gemini", hasCartesiaKey = false, cartesiaEnabled = false, hasGeminiKey = true, geminiTtsEnabled = true))
        // Auto mode with either cloud voice configured suppresses robotic local TTS
        assertTrue(NaturalVoicePipeline.shouldSuppressLocalTts("auto", hasCartesiaKey = true, cartesiaEnabled = true, hasGeminiKey = false, geminiTtsEnabled = false))
        assertTrue(NaturalVoicePipeline.shouldSuppressLocalTts("auto", hasCartesiaKey = false, cartesiaEnabled = false, hasGeminiKey = true, geminiTtsEnabled = true))
        // Explicit offline or local_tts or zero cloud keys still allow local fallback
        assertFalse(NaturalVoicePipeline.shouldSuppressLocalTts("offline", hasCartesiaKey = true, cartesiaEnabled = true, hasGeminiKey = true, geminiTtsEnabled = true))
        assertFalse(NaturalVoicePipeline.shouldSuppressLocalTts("local_tts", hasCartesiaKey = false, cartesiaEnabled = false, hasGeminiKey = false, geminiTtsEnabled = false))
        assertFalse(NaturalVoicePipeline.shouldSuppressLocalTts("auto", hasCartesiaKey = false, cartesiaEnabled = false, hasGeminiKey = false, geminiTtsEnabled = false))
    }
}
