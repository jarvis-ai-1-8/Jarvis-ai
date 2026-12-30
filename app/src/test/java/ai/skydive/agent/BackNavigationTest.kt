package ai.skydive.agent
import ai.skydive.agent.automation.BackNavigation
import ai.skydive.agent.automation.BackNavigation.Target.*
import org.junit.Test
import org.junit.Assert.*

class BackNavigationTest {
    @Test fun returnsFromChat() {
        for (s in listOf("इस chat से बाहर निकलो","Chat से बाहर निकलो","is chat se bahar niklo","go back from this chat","चैट से बाहर आओ"))
            assertEquals(s, CHAT, BackNavigation.parse(s))
    }
    @Test fun playerAndSingle() {
        for(s in listOf("reel se bahar niklo","exit reels","रील्स से वापस जाओ","इस reel से बाहर निकलो"))
            assertEquals(s, PLAYER, BackNavigation.parse(s))
        for (s in listOf("back हो","back ho","go back","अब वापस जाओ","बैक करो"))
            assertEquals(s, ONE, BackNavigation.parse(s))
    }
    @Test fun notQuotedOrDestructive() {
        for(s in listOf("message Sarfaraz go back","don't go back","leave the group","send back to Mom","exit Jarvis","delete chat","back up this chat"))
            assertNull(s,BackNavigation.parse(s))
    }
}
