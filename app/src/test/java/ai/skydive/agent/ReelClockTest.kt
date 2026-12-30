package ai.skydive.agent

import ai.skydive.agent.automation.PlaybackControl
import ai.skydive.agent.automation.ReelEndDetector
import ai.skydive.agent.capabilities.InstantIntentRouter
import org.junit.Assert.*
import org.junit.Test

class ReelClockTest {
    @Test fun shortVideoRequestsBeatGenericScrolling() {
        mapOf("auto scroll Instagram reels" to "instagram",
            "Instagram Lite auto scroll kar do" to "instagram lite",
            "ऑटो स्क्रॉल फेसबुक रील्स" to "facebook",
            "auto scroll facebook lite reels" to "facebook lite",
            "auto scroll YouTube Shorts" to "youtube",
            "TikTok auto scroll" to "tiktok",
            "रील खत्म होने पर अगली रील चलाओ" to "current").forEach { (text,target) ->
                val match=InstantIntentRouter.parseAction(text)
                assertEquals(text,"reels_autoscroll",match?.kind)
                assertEquals(text,target,match?.target)
            }
        assertEquals("auto_scroll_start",InstantIntentRouter.parseAction("auto scroll down")?.kind)
        assertFalse(PlaybackControl.requestedReels("message Sam to auto scroll reels"))
        assertNull(InstantIntentRouter.parseAction("auto scroll mat karo"))
    }
    @Test fun stopsDoNotBecomeStarts() {
        listOf("ऑटो स्क्रॉल बंद कर दो","auto scroll ko band kar do","stop reels auto scroll",
            "Instagram auto scroll off","stop auto scroll now","ऑटो स्क्रॉल रोक दो").forEach {
            assertTrue(it, PlaybackControl.stopPhrase(it))
            assertFalse(it,PlaybackControl.requestedReels(it))
            assertTrue(it,InstantIntentRouter.parseAction(it)?.kind?.endsWith("_stop")==true)
        }
    }
    @Test fun playbackSessionHasToBeValid() {
        assertEquals(50f,PlaybackControl.sessionPercent(2000,10000,1000,2500,2f),.01f)
        assertEquals(100f,PlaybackControl.sessionPercent(2000,10000,1000,9000,1f),.01f)
        assertEquals(-1f,PlaybackControl.sessionPercent(2000,10000,1000,10000,1f),.01f)
        assertEquals(-1f,PlaybackControl.sessionPercent(0,0,1000,2000,1f),.01f)
        assertEquals(-1f,PlaybackControl.sessionPercent(0,10000,1000,2000,0f),.01f)
        assertEquals(-1f,PlaybackControl.sessionPercent(0,10000,1000,500,1f),.01f)
    }
    @Test fun playbackDeadlineUsesSpeedAndRoundsUp() {
        assertEquals(1L, PlaybackControl.remainingMs(9999,10000,1000,1000,2f))
        assertEquals(0L, PlaybackControl.remainingMs(9000,10000,1000,1500,2f))
        assertEquals(1500L, PlaybackControl.remainingMs(9000,10000,1000,1500,.5f))
        assertNull(PlaybackControl.remainingMs(9000,10000,1000,1500,0f))
    }
    @Test fun spokenProgressAndLoop() {
        assertEquals(35f,PlaybackControl.clockPercent("Video progress, 0:07 out of 0:20"),.01f)
        assertEquals(54.5f,PlaybackControl.namedProgress("54.5%"),.01f)
        assertEquals(-1f,PlaybackControl.namedProgress("Volume 90%"),.01f)
        val d=ReelEndDetector()
        assertEquals(2,listOf(10f,70f,99f,1f,2f,7f,75f,100f,100f,100f).count(d::observe))
    }

    @Test fun wholeSecondCounterLoopsWithoutShowingDuration() {
        for (duration in 2..60) {
            val detector = ReelEndDetector()
            var now = 0L
            fun tick(t: Int) = detector.observeClock(PlaybackControl.PlayerClock(t, duration), now.also { now += 500 })
            repeat(duration) { assertFalse(tick(it)); assertFalse(tick(it)) }
            assertTrue("duration $duration", tick(0))
            assertFalse(tick(0))
            assertFalse(tick(1))
        }
    }

    @Test fun pauseSeekAndChangeOfDurationDoNotFinish() {
        val detector = ReelEndDetector()
        var now = 0L
        fun tick(t: Int, length: Int = 10) = detector.observeClock(PlaybackControl.PlayerClock(t, length), now.also { now += 1000 })
        listOf(0, 1, 2, 8, 8, 8, 0, 9, 0, 7, 8, 9).forEach { assertFalse(tick(it)) }
        assertFalse(tick(0, 5))
        assertFalse(tick(1, 5))
    }

    @Test fun explicitEndDoesNotSwipeAgainOnReplay() {
        val detector = ReelEndDetector()
        val samples = listOf("0:07 / 0:10", "0:08 / 0:10", "0:09 / 0:10", "0:10 / 0:10", "0:00 / 0:10")
        assertEquals(listOf(false,false,false,true,false), samples.mapIndexed { i, sample ->
            detector.observeClock(PlaybackControl.playerClock(sample)!!, i * 1000L)
        })
    }

    @Test fun fastSeekDuringLastSecondIsNotAReplay() {
        val detector = ReelEndDetector()
        listOf(7, 8, 9, 0).zip(listOf(0L, 1000L, 2000L, 2050L)).forEach { (t, now) ->
            assertFalse(detector.observeClock(PlaybackControl.PlayerClock(t, 10), now))
        }
    }
}
