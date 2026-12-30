package ai.skydive.agent
import ai.skydive.agent.ui.*
import org.junit.Test
import org.junit.Assert.*

class SettingsSearchTest {
    @Test fun findsRealSections() {
        assertEquals(PrefPage.CONTACT, searchPages("Whats App").first())
        assertTrue(searchPages("auto scroll").contains(PrefPage.GUIDE))
        assertEquals(PrefPage.ACCESS, searchPages("permissions").first())
        assertEquals(PrefPage.MCP,searchPages("Anti-Gem MCP").first())
        assertEquals(PrefPage.OFFLINE,searchPages("ऑफलाइन").first())
    }
    @Test fun emptyAndUnknown() {
        assertEquals(mainPages,searchPages("  "))
        assertTrue(searchPages("unknownzz").isEmpty())
    }
}
