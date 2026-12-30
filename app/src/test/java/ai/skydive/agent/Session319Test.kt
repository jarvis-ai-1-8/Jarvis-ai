package ai.skydive.agent
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.brain.JarvisCommandRouter
import ai.skydive.agent.ui.*
import org.junit.Assert.*
import org.junit.Test
class Session319Test {
    @Test fun sleepIsExplicit() {
        for (s in listOf("पूरी ऐप सो जाओ","पूरी app को quit","बंद हो जाओ","good night Jarvis","quit the whole app"))
            assertTrue(s,JarvisPolicy.exits(s))
        for (s in listOf("close YouTube","stop scrolling","send good night to Mom","don't quit Jarvis","close the floating video"))
            assertFalse(s,JarvisPolicy.exits(s))
    }
    @Test fun videoTaskIsNotPlayback() {
        assertEquals("video_gen",JarvisCommandRouter.classifyHeavyAntiGemTask("Generate a short video of Nepal"))
        assertEquals("video_gen",JarvisCommandRouter.classifyHeavyAntiGemTask("वीडियो बना दो"))
        assertNull(JarvisCommandRouter.classifyHeavyAntiGemTask("Play the next video"))
    }
    @Test fun minimalSettings() {
        assertTrue(mainPages.contains(PrefPage.ACCESS))
        assertTrue(mainPages.contains(PrefPage.PHONE))
        assertEquals(PrefPage.GUIDE,mainPages.last())
        assertEquals("Listening",mcpLabel(true,true,true,null))
        assertNotEquals("Listening",mcpLabel(true,false,true,null))
    }
}
