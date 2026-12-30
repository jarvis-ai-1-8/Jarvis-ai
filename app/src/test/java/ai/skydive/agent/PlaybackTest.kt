package ai.skydive.agent

import ai.skydive.agent.automation.*
import ai.skydive.agent.capabilities.InstantIntentRouter
import org.junit.Assert.*
import org.junit.Test

class PlaybackTest {
    @Test fun onlyValidPlaybackClocks() {
        assertEquals(40f,PlaybackControl.clockPercent("0:12 / 0:30"),0.01f)
        assertEquals(100f,PlaybackControl.clockPercent("1:02 of 1:02"),0.01f)
        listOf("0:04","0:00 / 0:00","2:08 / 0:36","1:75 / 2:01","comment 0:11 / 0:12").forEach {
            assertEquals(-1f,PlaybackControl.clockPercent(it),0.01f)
        }
    }
    @Test fun interrupts() {
        listOf("Stop!", "स्टॉप", "stop scrolling", "Jarvis, stop", "रुक जाओ", "स्क्रॉल बंद कर दो","stop reels","stop stop").forEach {
            assertTrue(it,PlaybackControl.stopPhrase(it))
        }
        listOf("don't stop","message Sam stop","stop tomorrow","stop YouTube").forEach { assertFalse(it,PlaybackControl.stopPhrase(it)) }
    }
    @Test fun noEarlySwipeOrRepeat() {
        val d=ReelEndDetector()
        repeat(100) { assertFalse(d.observe(-1f)) }
        listOf(5f,70f,94f,99f,99f).forEach { assertFalse(d.observe(it)) }
        assertTrue(d.observe(100f))
        repeat(5) { assertFalse(d.observe(100f)) }
        assertFalse(d.observe(1f))
        assertFalse(d.observe(97f))
        assertTrue(d.observe(3f))
    }
    @Test fun staticOrMissingIsNotAnEnd() {
        val d=ReelEndDetector()
        listOf(100f,100f,Float.NaN,0f,-1f,50f,0f).forEach { assertFalse(d.observe(it)) }
    }
    @Test fun videoClose() {
        listOf("Close YouTube","YouTube को बंद कर दो","इसको बंद कर दो","close the floating video","close pip","वीडियो बंद करो").forEach {
            assertTrue(it,PlaybackControl.closeVideo(it))
        }
        listOf("don't close youtube","send close video","close whatsapp","close Jarvis").forEach { assertFalse(it,PlaybackControl.closeVideo(it)) }
    }
    @Test fun watchUntilEnd() {
        listOf("रील खत्म हो तो अगली रील स्क्रॉल करो","scroll when each YouTube short ends","auto scroll after each reel finishes").forEach {
            assertTrue(it,PlaybackControl.endMode(it))
            assertEquals("reels_autoscroll",InstantIntentRouter.parseAction(it)?.kind)
        }
        assertFalse(PlaybackControl.endMode("don't scroll after reel ends"))
    }
    @Test fun sendsOnlyWithDirectCommand() {
        assertTrue(ScreenCommands.isSend("click click on send"))
        assertTrue(ScreenCommands.isSend("सेंड करो"))
        assertFalse(ScreenCommands.isSend("do not click send"))
    }
}
