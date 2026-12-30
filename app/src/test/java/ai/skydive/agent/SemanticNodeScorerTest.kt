package ai.skydive.agent

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.automation.SemanticNodeScorer
import ai.skydive.agent.automation.TapTarget
import ai.skydive.agent.automation.TargetIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticNodeScorerTest {

    private val screenH = 2400

    private fun node(
        id: String,
        label: String,
        resId: String,
        topPx: Int,
        bottomPx: Int,
        clickable: Boolean = true,
        editable: Boolean = false
    ) = UiNodeSnapshot(
        id = id,
        label = label,
        hint = "",
        className = if (editable) "EditText" else "View",
        viewIdResourceName = resId,
        leftPx = 100,
        topPx = topPx,
        rightPx = 400,
        bottomPx = bottomPx,
        normCenterX = 0.25f,
        normCenterY = ((topPx + bottomPx) / 2f) / screenH.toFloat(),
        clickable = clickable,
        editable = editable,
        scrollable = false,
        checked = false,
        focused = false,
        password = false
    )

    @Test
    fun instagramReelsStronglySelectsClipsTabAndExcludesDirectMessages() {
        val dm = node("#P1", "Direct messages", "com.instagram.android:id/direct_tab", 100, 200)
        val inbox = node("#P2", "Messages", "com.instagram.android:id/inbox_tab", 100, 200)
        val profile = node("#P3", "Profile", "com.instagram.android:id/profile_tab", 2200, 2360)
        val clips = node("#P4", "Reels", "com.instagram.android:id/clips_tab", 2200, 2360)

        assertTrue(SemanticNodeScorer.scoreSemanticMatch("reels", dm, screenH, "com.instagram.android") <= -100)
        assertTrue(SemanticNodeScorer.scoreSemanticMatch("रील्स", inbox, screenH, "com.instagram.android") <= -100)
        assertTrue(SemanticNodeScorer.scoreSemanticMatch("reels", profile, screenH, "com.instagram.android") <= -100)

        val picked = SemanticNodeScorer.findBestSemanticNode(
            "रील खोलो",
            listOf(dm, inbox, profile, clips),
            screenH,
            "com.instagram.android"
        )
        assertEquals(clips, picked)
    }

    @Test
    fun youtubeSeparatesSubscribeButtonFromBellNotificationToggle() {
        val subscribe = node("#P1", "Subscribe", "com.google.android.youtube:id/subscribe_button", 900, 1000)
        val bell = node("#P2", "Notifications", "com.google.android.youtube:id/notification_toggle_button", 900, 1000)

        assertEquals(
            subscribe,
            SemanticNodeScorer.findBestSemanticNode("सब्सक्राइब", listOf(bell, subscribe), screenH, "com.google.android.youtube")
        )
        assertTrue(SemanticNodeScorer.scoreSemanticMatch("subscribe", bell, screenH, "com.google.android.youtube") <= -100)

        assertEquals(
            bell,
            SemanticNodeScorer.findBestSemanticNode("bell घंटी", listOf(subscribe, bell), screenH, "com.google.android.youtube")
        )
        assertTrue(SemanticNodeScorer.scoreSemanticMatch("bell", subscribe, screenH, "com.google.android.youtube") <= -100)
    }

    @Test
    fun telegramFacebookAndContactsResolveSearchReelsAndCallReliably() {
        val tgSearch = node("#P1", "Search", "org.telegram.messenger:id/menu_search", 100, 210, editable = false)
        val tgInput = node("#P2", "", "org.telegram.messenger:id/search_edit_text", 100, 210, editable = true)
        val tgChat = node("#P3", "Pinned chat", "org.telegram.messenger:id/chat_row", 500, 680)
        val bestTg = SemanticNodeScorer.findBestSemanticNode("सर्च", listOf(tgChat, tgSearch, tgInput), screenH, "org.telegram.messenger")
        assertNotNull(bestTg)
        assertTrue(bestTg == tgSearch || bestTg == tgInput)

        val fbReels = node("#P1", "Reels", "com.facebook.katana:id/reels_tab", 2200, 2360)
        val fbMsg = node("#P2", "Messenger", "com.facebook.katana:id/messenger_tab", 100, 200)
        assertEquals(fbReels, SemanticNodeScorer.findBestSemanticNode("reels", listOf(fbMsg, fbReels), screenH, "com.facebook.katana"))

        val dial = node("#P1", "Call", "com.google.android.contacts:id/call_button", 1200, 1320)
        val cancel = node("#P2", "Cancel", "com.google.android.contacts:id/cancel_button", 1200, 1320)
        assertEquals(dial, SemanticNodeScorer.findBestSemanticNode("कॉल", listOf(cancel, dial), screenH, "com.google.android.contacts"))
    }

    @Test
    fun deadNodePenaltyDemotesUnresponsiveWrapperControl() {
        val deadWrapper = node("#P1", "Reels", "com.instagram.android:id/clips_tab", 2200, 2360)
        val liveInner = node("#P2", "Reels", "com.instagram.android:id/tab_clips_icon", 2210, 2350)
        val now = 10_000L
        val penalties = mapOf(SemanticNodeScorer.deadNodeKey("com.instagram.android", deadWrapper) to (now + 12_000L))
        val picked = SemanticNodeScorer.findBestSemanticNode(
            "reels",
            listOf(deadWrapper, liveInner),
            screenH,
            "com.instagram.android",
            deadNodePenalties = penalties,
            nowMs = now
        )
        assertEquals(liveInner, picked)
    }

    @Test
    fun subscribeExcludesUnsubscribeAndReelSubActionsAvoidTabHijackAndShortWordsUseBoundaries() {
        val unsubscribe = node("#P1", "Unsubscribe", "com.google.android.youtube:id/subscribe_button", 900, 1000)
        val subscribe = node("#P2", "Subscribe", "com.google.android.youtube:id/subscribe_btn", 900, 1000)
        assertTrue(SemanticNodeScorer.scoreSemanticMatch("subscribe", unsubscribe, screenH, "com.google.android.youtube") <= -100)
        assertEquals(subscribe, SemanticNodeScorer.findBestSemanticNode("subscribe", listOf(unsubscribe, subscribe), screenH, "com.google.android.youtube"))

        val clipsTab = node("#P1", "Reels", "com.instagram.android:id/clips_tab", 2200, 2360)
        val commentBtn = node("#P2", "Comment", "com.instagram.android:id/reel_comment_button", 1600, 1700)
        assertEquals(commentBtn, SemanticNodeScorer.findBestSemanticNode("reels comment", listOf(clipsTab, commentBtn), screenH, "com.instagram.android"))

        val bookBtn = node("#P1", "Book", "com.example.app:id/book_btn", 800, 900)
        val okBtn = node("#P2", "OK", "com.example.app:id/confirm_ok", 1400, 1500)
        assertEquals(okBtn, SemanticNodeScorer.findBestSemanticNode("ok", listOf(bookBtn, okBtn), screenH, "com.example.app"))
    }

    @Test fun adjacentButtonsNeverAttractOutsideTaps() {
        val send = node("#P1", "Send", "send", 100, 180)
        val share = node("#P2", "Share", "share", 180, 210)
        val both = listOf(send, share)
        assertEquals(null, TapTarget.at(listOf(send.copy(label = "", hint = "", viewIdResourceName = "")), 200f, 179f, ""))
        assertEquals(null, TapTarget.at(listOf(send.copy(clickable = false, editable = true)), 200f, 179f, "Send"))
        assertEquals(send, TapTarget.at(both, 200f, 179f, "Send button"))
        assertEquals(null, TapTarget.at(both, 200f, 180f, "Send"))
        assertEquals(share, TapTarget.at(both, 200f, 180f, ""))
        assertEquals(null, TapTarget.at(both, 200f, 211f, ""))
        assertEquals(null, TapTarget.at(both + send.copy(id = "#P3"), 200f, 170f, "Send"))
        assertEquals(null, TapTarget.at(both + send.copy(password = true), 200f, 170f, "Send"))
    }

    @Test fun numberedTargetsSurviveReorderingButNeverTransferToAnotherButton() {
        val ids = TargetIds()
        val a = node("", "Send", "send", 100, 180)
        val b = node("", "Share", "share", 180, 210)
        val original = ids.assign("chat", listOf(a,b))
        assertEquals(original.reversed(), ids.assign("chat", listOf(b,a)))
        val changed = ids.assign("chat", listOf(a.copy(label = "Record"))).single()
        assertTrue(original.none { it.id == changed.id })
        assertTrue(ids.assign("other", listOf(changed)).single().id != changed.id)
    }

    @Test fun oppositeActionsCannotWinBySubstringOrResourceId() {
        val opposite = node("#P1", "Unfollow", "follow", 100, 180)
        assertEquals(null, SemanticNodeScorer.findBestSemanticNode("Follow", listOf(opposite), screenH))
        val save = node("#P2", "Save", "save", 100, 180)
        val saveAs = node("#P3", "Save as", "save", 180, 260)
        assertEquals(save, SemanticNodeScorer.findBestSemanticNode("Save", listOf(saveAs, save), screenH))
    }
}
