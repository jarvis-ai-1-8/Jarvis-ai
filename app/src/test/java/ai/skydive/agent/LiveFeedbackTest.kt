package ai.skydive.agent

import ai.skydive.agent.service.McpState
import ai.skydive.agent.voice.CloudVoiceGate
import ai.skydive.agent.voice.LiveFeedbackAcoustics
import ai.skydive.agent.voice.SpeechSilence
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveFeedbackTest {
    @Test fun quietOnlyMatchesAnEntireCommand() {
        listOf("चुप हो जाओ।", "Silent हो जाओ", "Jarvis, silent ho jao!", "please stop speaking",
            "be quiet", "अब चुप रहो", "बोलना बंद करो", "stop talking").forEach {
            assertTrue(it, SpeechSilence.matches(it))
        }
        listOf("don't stop talking", "set my phone to silent", "stop scrolling", "क्या चुप हो जाओ का मतलब है?",
            "type stop speaking", "turn on silent mode", "tell him to be quiet", "चुप मत हो जाओ").forEach {
            assertFalse(it, SpeechSilence.matches(it))
        }
    }

    @Test fun localEchoGuardEndsAfterShortTail() {
        LiveFeedbackAcoustics.start()
        assertTrue(LiveFeedbackAcoustics.audible(100L))
        LiveFeedbackAcoustics.stop(100L)
        assertTrue(LiveFeedbackAcoustics.audible(249L))
        assertFalse(LiveFeedbackAcoustics.audible(250L))
    }

    @Test fun onlyTheLiveOwnerCanSpeakItsLocalResult() {
        val gate = CloudVoiceGate()
        val live = Any()
        val other = Any()
        assertFalse(gate.allowsFeedback(live))
        gate.claim(live)
        assertFalse(gate.allowsLocal())
        assertTrue(gate.allowsFeedback(live))
        assertFalse(gate.allowsFeedback(other))
        gate.claim(other)
        assertFalse(gate.allowsFeedback(live))
        gate.release(other)
        assertTrue(gate.allowsFeedback(live))
        gate.release(live)
        assertFalse(gate.allowsFeedback(live))
    }

    @Test fun feedbackRequiresActiveUnmutedCallAndDoesNotFallBackToChatSpeech() {
        McpState.resetForTest()
        try {
            val spoken = mutableListOf<String?>()
            McpState.registerLiveFeedbackHook { spoken.add(it) }
            McpState.registerFastSpeakHook { fail("Generic fast speech must stay separate") }
            McpState.speakLiveFeedback("before call")
            McpState.setLiveCall(true)
            McpState.speakLiveFeedback("About opened.")
            McpState.stopLocalFeedback()
            McpState.setCallMuted(true)
            McpState.speakLiveFeedback("while muted")
            McpState.setLiveCall(false)
            McpState.speakLiveFeedback("after call")
            assertEquals(listOf("About opened.", null), spoken)
        } finally {
            McpState.resetForTest()
        }
    }

    @Test fun apiVoiceRoutesSuppressLocalTts() {
        val np = ai.skydive.agent.voice.NaturalVoicePipeline
        assertTrue(np.isApiVoiceRoute("cartesia"))
        assertTrue(np.isApiVoiceRoute("cartesia_no_voice"))
        assertTrue(np.isApiVoiceRoute("gemini"))
        assertFalse(np.isApiVoiceRoute("offline"))
        assertFalse(np.isApiVoiceRoute("local_tts"))
    }
}
