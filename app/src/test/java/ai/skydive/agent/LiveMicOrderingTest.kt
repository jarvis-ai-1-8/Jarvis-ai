package ai.skydive.agent

import ai.skydive.agent.voice.LiveMicQueue
import ai.skydive.agent.voice.SilentContinuousAudioSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveMicOrderingTest {
    @Test
    fun endpointStaysBehindLastPcmAndAheadOfNextTurn() {
        val queue = LiveMicQueue("end")
        queue.offer("a")
        queue.offer("b")
        queue.endSpeech()
        queue.offer("c")
        assertEquals(listOf("a", "b", "end", "c"), generateSequence { queue.poll() }.toList())
        assertTrue(queue.ready.tryReceive().isFailure)
    }

    @Test
    fun muteDiscardsPendingAudioAndRejectsLateCapture() {
        val queue = LiveMicQueue("end")
        queue.offer("old")
        queue.setMuted(true)
        queue.offer("stale")
        queue.endSpeech()
        queue.setMuted(true)
        assertEquals("end", queue.poll())
        assertNull(queue.poll())
        queue.setMuted(false)
        queue.offer("new")
        assertEquals("new", queue.poll())
        queue.close()
        queue.offer("after close")
        assertNull(queue.poll())
    }

    @Test
    fun slowWriterRetainsEndpointAndBoundsBacklog() {
        val queue = LiveMicQueue("end")
        queue.offer("first")
        queue.endSpeech()
        repeat(64) { queue.offer(it.toString()) }
        val pending = generateSequence { queue.poll() }.toList()
        assertEquals(32, pending.size)
        assertEquals("end", pending.first())
        assertEquals("63", pending.last())
    }

    @Test
    fun partialRingAfterResetStartsAtFirstNewFrame() {
        assertEquals(8, SilentContinuousAudioSession.preRollStart(11, 3, 20))
        assertEquals(18, SilentContinuousAudioSession.preRollStart(1, 3, 20))
        assertEquals(4, SilentContinuousAudioSession.preRollStart(4, 20, 20))
    }
}
