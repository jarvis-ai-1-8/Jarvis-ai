package ai.skydive.agent

import ai.skydive.agent.accessibility.*
import ai.skydive.agent.automation.InstagramVoice
import ai.skydive.agent.automation.InstagramVoice.Action.*
import ai.skydive.agent.core.JarvisPolicy
import org.junit.Assert.*
import org.junit.Test

class InstagramVoiceTest {
    private val pkg = "com.instagram.lite"
    private fun button(label:String, x:Int, id:String="") = UiNodeSnapshot(
        "#$x",label,"","View",id,x-75,2240,x+75,2380,.1f,.95f,true,false,false,false,false,false)
    private fun feed(vararg items:UiNodeSnapshot) = UiTreeSnapshot(1L,pkg,1080,2412,0L,items.toList())

    @Test fun nonClickableBottomIcons() {
        val reels=button("Reels",324,"id/clips_tab").copy(clickable=false)
        val profile=button("Profile",972,"id/profile_tab").copy(clickable=false)
        assertEquals(reels,InstagramVoice.tab(feed(reels,profile),REELS))
        assertEquals(profile,InstagramVoice.tab(feed(reels,profile),PROFILE))
        assertNull(InstagramVoice.tab(feed(reels,button("Send",324)),REELS))
        assertNull(InstagramVoice.tab(feed(reels,reels.copy(id="second",leftPx=600,rightPx=720)),REELS))
    }
    @Test fun spokenReelsVariants() {
        listOf("reels पे button पे click करो.", "रील्स पर बटन पे क्लिक करो", "reels pe button pe click karo",
            "Open the real button","open the read option","click the reel option","open reels",
            "रील के बटन पे क्लिक करो","चलो रील्स","Reel button pe click kar do","रील्स खोलो",
            "रील के बटन पे क्लिक कर हम रील देखने वाले हैं").forEach {
            assertEquals(it, REELS, InstagramVoice.parse(it,pkg))
        }
    }
    @Test fun autoAndMessagesAreSeparate() {
        listOf("auto-scroll mode on कर दो","auto scroll","ऑटो स्क्रॉल मोड ऑन कर दो","auto scroll mode on kar do").forEach {
            assertEquals(it,AUTO,InstagramVoice.parse(it,pkg))
        }
        listOf("Click the message button","open messages","मैसेज वाला बटन खोलो").forEach {
            assertEquals(it,MESSAGES,InstagramVoice.parse(it,pkg))
        }
    }
    @Test fun refuseOtherAppsAndConversation() {
        listOf("don't open reels","stop auto scroll","read my messages","why did you click reels",
            "send a message","रील्स मत खोलो","open reels and like it").forEach {
            assertNull(it,InstagramVoice.parse(it,pkg))
        }
        assertNull(InstagramVoice.parse("open the read option","com.reader"))
    }
    @Test fun bottomRowWithFeedShareAndUnreadBadge() {
        val reels=button("Reels, tab, 2 of 5",324)
        val messages=button("Messages, 3 unread messages",540)
        val screen=feed(button("Home",108),reels,messages,button("Search",756),button("Profile",972),
            button("Share",470,"send"),button("Reels",470).copy(topPx=540,bottomPx=630))
        assertEquals(reels,InstagramVoice.tab(screen,REELS))
        assertEquals(messages,InstagramVoice.tab(screen,MESSAGES))
        assertNull(InstagramVoice.tab(feed(button("Share",540),button("Message",324)),MESSAGES))
        assertNull(InstagramVoice.tab(feed(reels,button("Reels",756)),REELS))
    }
    @Test fun labelInsideButtonAndEditor() {
        val button=button("",324,"id/clips_tab")
        val label=button.copy(id="child",label="Reels",viewIdResourceName="",clickable=false)
        assertEquals(button,InstagramVoice.tab(feed(button,label),REELS))
        assertNull(InstagramVoice.tab(feed(label),REELS))
        assertNull(InstagramVoice.tab(feed(button,label.copy(editable=true,focused=true)),REELS))
    }

    @Test fun reelsWorksWithTallNavBarAndGenericTabWrapper() {
        val wrapper = UiNodeSnapshot("wrap", "Reels, tab, 4 of 5", "", "FrameLayout",
            "com.instagram.android:id/tab_bar_item", 480, 1860, 620, 2000, .5f, .80f,
            true, false, false, false, false, false)
        val icon = wrapper.copy(id = "icon", label = "Reels, new", viewIdResourceName = "", clickable = false)
        assertEquals(wrapper, InstagramVoice.tab(feed(wrapper, icon), REELS))
    }
    @Test fun profileWithoutTabOnlyAllowsVerifiedBack() {
        val back = button("Back",80).copy(topPx=95,bottomPx=205)
        val follow = button("Follow",540).copy(topPx=510,bottomPx=610,leftPx=40,rightPx=1040)
        val counts = listOf("0 posts","0 followers","0 following").mapIndexed { i,label ->
            button(label, 375+i*230).copy(topPx=270,bottomPx=390)
        }
        val profile = feed(back,follow,*counts.toTypedArray())
        assertTrue(InstagramVoice.isProfile(profile))
        assertNull(InstagramVoice.tab(profile, REELS))
        assertEquals(back,InstagramVoice.profileBack(profile))
        assertNull(InstagramVoice.profileBack(feed(follow,*counts.toTypedArray())))
        assertNull(InstagramVoice.profileBack(feed(back,follow)))
        assertNull(InstagramVoice.profileBack(profile.copy(foregroundPackage="com.other")))
    }
    @Test fun rejectProfileEvenWhenIdsAreStaleOrLabelsOverlap() {
        val clips = button("Reels",324,"id/clips_tab")
        for (wrong in listOf("Profile","Follow","Your profile","Following")) {
            assertNull(InstagramVoice.tab(feed(clips.copy(label=wrong)),REELS))
            assertNull(InstagramVoice.tab(feed(clips,button(wrong,324).copy(clickable=false)), REELS))
            assertNull(InstagramVoice.tab(feed(clips.copy(label="",hint=wrong)),REELS))
        }
        assertNull(InstagramVoice.tab(feed(button("Reels",972,"id/avatar_tab")),REELS))
        val upperContainer = button("",324,"id/PROFILE_CONTAINER").copy(leftPx=220,rightPx=428)
        val innerReels = button("Reels",324,"id/CLIPS_TAB").copy(clickable=false)
        assertNull(InstagramVoice.tab(feed(upperContainer,innerReels),REELS))
        assertNull(InstagramVoice.parse("reels पे button पे click मत करो",pkg))
        assertNull(InstagramVoice.parse("reels pe button pe click nahi karo",pkg))
        assertNull(InstagramVoice.parse("reels pe button pe click mat karo",pkg))
        assertNull(InstagramVoice.parse("रील्स नहीं खोलो",pkg))
    }
    @Test fun quitOnlyOnCommand() {
        assertTrue(JarvisPolicy.exits("Quit and go home"))
        assertTrue(JarvisPolicy.exits("क्विट कर दो"))
        assertFalse(JarvisPolicy.exits("don't quit and go home"))
    }

    @Test fun ownProfileAndInboxAreDistinctFromFeedActions() {
        val me = button("Your profile, tab, 5 of 5",972)
        val reel = button("Reels",324)
        val follow = button("Follow",540)
        val inbox = button("Message",756)
        assertEquals(PROFILE,InstagramVoice.parse("प्रोफाइल पर क्लिक करो",pkg))
        assertEquals(PROFILE,InstagramVoice.parse("click my profile",pkg))
        assertEquals(me,InstagramVoice.tab(feed(me,reel,follow,inbox),PROFILE))
        assertEquals(inbox,InstagramVoice.tab(feed(me,reel,follow,inbox),MESSAGES))
        assertNull(InstagramVoice.tab(feed(reel,follow),PROFILE))
        assertEquals(AUTO,InstagramVoice.parse("ऑटो scroll चालू कर दो",pkg))
    }
}
