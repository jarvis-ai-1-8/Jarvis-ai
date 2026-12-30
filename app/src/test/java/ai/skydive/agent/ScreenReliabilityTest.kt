package ai.skydive.agent

import ai.skydive.agent.accessibility.*
import ai.skydive.agent.automation.ReelEndDetector
import ai.skydive.agent.automation.ScreenVoice
import ai.skydive.agent.service.McpState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.junit.Assert.*
import org.junit.Test

class ScreenReliabilityTest {
    private val row = UiNodeSnapshot("#P2","Test Channel, 12 new posts","","View","dev:id/chat",
        5,280,990,380,.5f,.3f,true,false,false,false,false,false)

    @Test fun renewalIsBoundToOneEpochWindowAndControl() {
        val before = ScreenStamp(12,5,"dev.test",8)
        val live = before.copy(epoch=13)
        assertTrue(before.canRenew(12,live))
        assertFalse(before.canRenew(12,live.copy(takeover=6)))
        assertFalse(before.canRenew(12,live.copy(epoch=14)))
        assertFalse(before.canRenew(12,live.copy(window=9)))
        assertFalse(before.canRenew(12,live.copy(pkg="other")))
        val same = row.copy(id="#P3")
        assertEquals(same,ScreenReliability.freshMatch(row,listOf(same)))
        assertNull(ScreenReliability.freshMatch(row,listOf(same.copy(leftPx=20))))
        assertNull(ScreenReliability.freshMatch(row,listOf(same.copy(label="another"))))
        assertNull(ScreenReliability.freshMatch(row,listOf(same,row)))
    }

    @Test fun noKeyboardOrSystemOverlayTargets() {
        for(pkg in listOf("com.android.systemui","ai.skydive.agent","dev.test","com.test.inputmethod","android",""))
            assertFalse(ScreenReliability.appWindow(pkg,"dev.test"))
        assertTrue(ScreenReliability.appWindow("org.telegram.messenger","dev.test"))
        assertFalse(ScreenReliability.safeNavigation("Send","id/send"))
        assertTrue(ScreenReliability.safeNavigation("Reels, tab","id/clips_tab"))
    }

    @Test fun rangeAndWatchdogDoNotAdvancePausedOrIdenticalSamples() {
        val range = ReelEndDetector()
        repeat(8) { range.observe(96f) }
        assertFalse(range.nearRangeEnd())
        range.reset()
        listOf(80f,90f,94f).forEach { range.observe(it) }
        assertTrue(range.nearRangeEnd())
        val timer = ReelFallback()
        assertFalse(timer.due(0L,false,false))
        assertFalse(timer.due(12_999L,false,false))
        assertTrue(timer.due(13_000L,false,false))
        assertFalse(timer.due(15_000L,false,false))
        assertFalse(timer.due(28_000L,false,true))
        assertFalse(timer.due(42_000L,true,false))
        assertFalse(timer.due(43_000L,false,false))
    }

    @Test fun fullBurstSurvivesWithoutConflation() = runBlocking {
        val events = async(start=CoroutineStart.UNDISPATCHED) { McpState.cursorEvents.take(32).toList() }
        repeat(32) { McpState.notifyCursorPoint(25f,it.toFloat(),press=it%2==0) }
        assertEquals((0..31).toList(),withTimeout(1500L) { events.await() }.map { it.yPx.toInt() })
    }

    @Test fun partialChatNamesPreserveAmbiguity() {
        val t = UiTreeSnapshot(1,"org.telegram.messenger",1000,1800,0,listOf(row))
        assertEquals(listOf(row),ScreenVoice.matches(t,"test"))
        assertTrue(ScreenVoice.matches(t,"posts").isEmpty())
        assertEquals(2,ScreenVoice.matches(t.copy(nodes=listOf(row,row.copy(id="#P4",label="Test Two"))),"test").size)
    }
}
