package ai.skydive.agent

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.automation.ScreenCommands
import ai.skydive.agent.automation.SmartTaskPilot
import org.junit.Assert.*
import org.junit.Test

class ScreenCommandsTest {
    private fun node(label: String, y: Int, id: String = "") = UiNodeSnapshot(
        "#P$y", label, "", "Button", id, 60, y, 140, y + 60, .1f, .5f,
        true, false, false, false, false, false)
    private fun tree(vararg nodes: UiNodeSnapshot) = UiTreeSnapshot(1L, "com.instagram.android", 1080, 2000, 0L, nodes.toList())

    @Test fun sharedPointerMatchesAccessibleRolesWithoutGuessing() {
        val search = node("Search, tab, 4 of 5", 1810)
        val other = node("Search history", 1700)
        val target = ai.skydive.agent.automation.TapTarget
        assertEquals(listOf(search),target.named(listOf(search,other),"Search button"))
        assertTrue(target.named(listOf(other),"Search").isEmpty())
        assertTrue(target.named(listOf(search.copy(password=true)),"Search").isEmpty())
        assertEquals(2,target.named(listOf(search,search.copy(id="second")),"Search").size)
        assertTrue(target.named(listOf(node("Send money", 1500)), "Send").isEmpty())
        assertTrue(target.agrees(search, "Search"))
    }

    @Test fun repeatedClickKeepsProperNames() {
        assertEquals("yuras", SmartTaskPilot.parseInstantButtonClick("click, click on Yuras"))
        assertTrue(ScreenCommands.isSend("click, click, send message"))
        assertTrue(ScreenCommands.isSend("tac tac send"))
        assertFalse(ScreenCommands.isSend("do not click send"))
        assertTrue(ScreenCommands.isReels("open the reel option"))
        assertFalse(ScreenCommands.isReels("don't open reels"))
    }

    @Test fun reelsNeverUsesProfileOrFeed() {
        val profile = node("Profile", 1840, "id/profile_tab")
        val post = node("Watch more reels", 560)
        val reels = node("Reels, tab, 3 of 5", 1830, "com.instagram.android:id/clips_tab")
        assertEquals(reels, ScreenCommands.reelsTab(tree(profile, post, reels)))
        assertNull(ScreenCommands.reelsTab(tree(profile, post)))
        assertNull(ScreenCommands.reelsTab(tree(node("Reels", 1810), node("Reels", 1820))))
    }

    @Test fun composeFromCurrentChatList() {
        val request = "Click Yuras and message Hi, how are you, Yuras?"
        val order = ScreenCommands.chatInstruction(request, "com.facebook.orca")!!
        assertEquals("Yuras", order.recipient)
        assertEquals("Hi, how are you, Yuras?", order.messageText)
        assertNull(ScreenCommands.chatInstruction(request, "com.example.other"))
    }

    @Test fun chatMustBeUnique() {
        val y = node("Yuras", 400)
        val other = node("Yuras family", 520)
        assertEquals(y, ScreenCommands.recipient(tree(y, other), "yuras", .14f))
        assertNull(ScreenCommands.recipient(tree(y, node("Yuras", 800)), "Yuras", .14f))
        assertNull(ScreenCommands.recipient(tree(other), "Yuras", .14f))
    }

    @Test fun onlyVisibleNumbers() {
        val n = node("+1 202 555 0123", 300)
        assertTrue(ScreenCommands.isNumber("open WhatsApp and analyze the screen and tell me the number"))
        assertTrue(ScreenCommands.visibleNumber(tree(n)).contains("555"))
        assertFalse(ScreenCommands.visibleNumber(tree(n.copy(password = true))).contains("555"))
        assertFalse(ScreenCommands.visibleNumber(tree(n, node("+1 202 555 0111", 500))).contains("555"))
    }

    @Test fun headerMatchesFormattedPhoneNumbers() {
        assertTrue(ScreenCommands.headerMatchesRecipient("+91 98765 43210", "+919876543210"))
        assertTrue(ScreenCommands.headerMatchesRecipient("+977 982-1594372 · online", "+9779821594372"))
        assertFalse(ScreenCommands.headerMatchesRecipient("+91 98765 43211", "+919876543210"))
        assertFalse(ScreenCommands.headerMatchesRecipient("+91 98765 43210 Group", "+919876543210"))
        assertTrue(ScreenCommands.headerMatchesRecipient("Toshbri · active now", "toshbri"))
    }
}
