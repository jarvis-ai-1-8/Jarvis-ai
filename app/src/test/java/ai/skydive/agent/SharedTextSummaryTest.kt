package ai.skydive.agent

import ai.skydive.agent.brain.SharedTextSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedTextSummaryTest {
    @Test
    fun shortTextAndLinksArePreservedWithoutFetching() {
        assertEquals("", SharedTextSummary.summarize("  \r\n  "))
        assertEquals("Hi!", SharedTextSummary.summarize(" Hi! "))
        val url = "https://example.org/file.txt?v=3.5&lang=ne#part"
        assertEquals(url, SharedTextSummary.summarize(url))
        assertEquals("Cost is 3.5.\nSee $url", SharedTextSummary.summarize("Cost is 3.5. See $url"))
    }

    @Test
    fun handlesDandaJapaneseAndUnicodeWhitespace() {
        val input = "आज पानी पर्छ।आज छुट्टी है।「帰ります！」"
        assertEquals("आज पानी पर्छ।\nआज छुट्टी है।\n「帰ります！」", SharedTextSummary.summarize(input))
        assertEquals("पहिलो\nदोस्रो", SharedTextSummary.summarize("पहिलो\u2028दोस्रो"))
    }

    @Test
    fun selectsInformativeUniqueSentencesInSourceOrder() {
        val first = "The meeting starts at noon."
        val second = "Please bring two copies of the annual report."
        val third = "Voting ends on Friday at 4 PM."
        val text = "Hi! $first\nThe  meeting starts at noon.\n$second $third Bye."
        assertEquals(listOf(first, second, third), SharedTextSummary.summarize(text).lines())
    }

    @Test
    fun boundedInputAndPreviewNeverSplitSurrogates() {
        val preview = SharedTextSummary.summarize("a".repeat(358) + "🚀" + "x".repeat(18_000) + "\nOutside the limit.")
        assertEquals("a".repeat(358) + "…", preview)
        val dense = SharedTextSummary.summarize("a! ".repeat(6_000) + "ignored after limit")
        assertEquals("a!", dense)
        assertFalse(preview.contains("Outside"))
        assertTrue(preview.length <= 360)
    }
}
