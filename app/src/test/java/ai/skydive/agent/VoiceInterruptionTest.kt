package ai.skydive.agent

import ai.skydive.agent.voice.LiveReplyGate
import ai.skydive.agent.voice.SpeechEvidence
import org.junit.Assert.*
import org.junit.Test

class VoiceInterruptionTest {
    @Test fun speechSurvivesOneGapButSparseNoiseDoesNotTrigger() {
        val evidence = SpeechEvidence()
        repeat(30) { assertFalse(evidence.accept(it % 3 == 0, false)) }
        evidence.clear()
        for (v in listOf(true, true, false, true)) assertFalse(evidence.accept(v, false))
        assertTrue(evidence.accept(true, false))
        assertFalse(evidence.accept(true, false))
    }

    @Test fun launchGuardRequiresSustainedSpeech() {
        val evidence = SpeechEvidence()
        repeat(9) { assertFalse(evidence.accept(true, true)) }
        assertTrue(evidence.accept(true, true))
    }

    @Test fun delayedOutputCannotResumeAnInterruptedAnswer() {
        val gate = LiveReplyGate()
        gate.interrupt(10)
        assertTrue(gate.acceptOutput(11))
        gate.interrupt(20)
        assertFalse(gate.acceptOutput(300))
        gate.reset()
        assertTrue(gate.acceptOutput(301))
        gate.interrupt(400)
        assertFalse(gate.acceptOutput(2199))
        assertTrue(gate.acceptOutput(2200))
    }
}
