package ai.skydive.agent

import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.vision.IndexedScreenButton
import ai.skydive.agent.vision.LiveScreenMemoryEngine
import ai.skydive.agent.vision.LiveScreenSnapshot
import ai.skydive.agent.voice.JarvisLiveAudioEngine
import android.graphics.Rect
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionBackendTest {

    @Test
    fun compactTreePreservesFullResIdsZonesStatesAnd72CharLabels() {
        val longTitle = "Breaking Documentary: How Autonomous Systems Navigate Real Android Screens Without Lag!"
        val topBtn = UiNodeSnapshot(
            id = "#P1",
            label = "Notifications",
            hint = "",
            className = "ImageView",
            viewIdResourceName = "com.google.android.youtube:id/notification_toggle_button",
            leftPx = 880, topPx = 120, rightPx = 990, bottomPx = 220,
            normCenterX = 0.86f, normCenterY = 0.08f,
            clickable = true, editable = false, scrollable = false,
            checked = false, focused = false, password = false, selected = true
        )
        val midTxt = UiNodeSnapshot(
            id = "#P2",
            label = longTitle,
            hint = "",
            className = "TextView",
            viewIdResourceName = "com.google.android.youtube:id/video_title",
            leftPx = 40, topPx = 900, rightPx = 1040, bottomPx = 1050,
            normCenterX = 0.50f, normCenterY = 0.45f,
            clickable = false, editable = false, scrollable = false,
            checked = false, focused = true, password = false, selected = false
        )
        val botTab = UiNodeSnapshot(
            id = "#P3",
            label = "Reels",
            hint = "",
            className = "FrameLayout",
            viewIdResourceName = "com.instagram.android:id/clips_tab",
            leftPx = 540, topPx = 2200, rightPx = 756, bottomPx = 2340,
            normCenterX = 0.60f, normCenterY = 0.945f,
            clickable = true, editable = false, scrollable = false,
            checked = true, focused = false, password = false, selected = false
        )
        val tree = UiTreeSnapshot(
            epochId = 1L,
            foregroundPackage = "com.google.android.youtube",
            screenWidth = 1080,
            screenHeight = 2400,
            capturedAtMs = 100L,
            nodes = listOf(topBtn, midTxt, botTab)
        )
        val digest = SkydiveAccessibilityService.buildCompactTreeString(tree)
        assertTrue(digest.contains("[TOP] #P1[btn] \"Notifications\" #notification_toggle_button (selected) (860,80)"))
        assertTrue(digest.contains("[MID] #P2[txt] \"${longTitle.take(72)}\" #video_title (focused) (500,450)"))
        assertTrue(digest.contains("[BOT] #P3[btn] \"Reels\" #clips_tab (checked) (600,945)"))
    }

    @Test
    fun digestHashDeduplicatesStaticScreensAndDetectsChanges() {
        val base = LiveScreenSnapshot(
            timestampMs = 1L,
            packageName = "com.google.android.youtube",
            appName = "YouTube",
            isHomeScreenWallpaper = false,
            screenKind = "YouTube",
            headerLabels = listOf("YouTube"),
            contentSnippets = listOf("Video A by Channel 1"),
            buttons = listOf(IndexedScreenButton("#P1", "Subscribe", "sbscrb", Rect(0, 0, 10, 10), true, false)),
            jpegBytes = null,
            compactTree = "APP=com.google.android.youtube\n[TOP] #P1[btn] \"Subscribe\" #subscribe_button (800,120)"
        )
        val sameWithNewTimestamp = base.copy(timestampMs = 999L)
        val changed = base.copy(contentSnippets = listOf("Video B by Channel 2"))
        assertEquals(LiveScreenMemoryEngine.computeDigestHash(base), LiveScreenMemoryEngine.computeDigestHash(sameWithNewTimestamp))
        assertNotEquals(LiveScreenMemoryEngine.computeDigestHash(base), LiveScreenMemoryEngine.computeDigestHash(changed))
    }

    @Test
    fun silentLiveScreenPacketNeverForcesTurnComplete() {
        val pkt = JarvisLiveAudioEngine.buildSilentMemorySyncPacket("LIVE_SCREEN_RIGHT_NOW\nAPP=com.google.android.youtube")
        val obj = Json.parseToJsonElement(pkt).jsonObject["clientContent"]!!.jsonObject
        assertEquals(false, obj["turnComplete"]!!.jsonPrimitive.boolean)
    }
}
