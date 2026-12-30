package ai.skydive.agent

import ai.skydive.agent.brain.*
import org.junit.Assert.*
import org.junit.Test

class InboxReviewTest {
    @Test fun scopedReview() {
        assertTrue(InboxReview.requested("go in the whatsapp and analyze all new messages"))
        assertTrue(InboxReview.requested("WhatsApp ke naye messages padho"))
        assertFalse(InboxReview.requested("send a new WhatsApp message to John"))
        assertFalse(InboxReview.requested("explain new stories"))
    }
    @Test fun exactDictation() {
        assertEquals("Hi, Yuras!",InboxReview.replyBody("reply him Hi, Yuras!"))
        assertEquals("",InboxReview.replyBody("reply him"))
        assertEquals("",InboxReview.replyBody("do not reply him hello"))
        assertEquals("कल मिलते हैं",InboxReview.replyBody("उसे रिप्लाई करो कल मिलते हैं"))
    }
    @Test fun sensitivePreviews() {
        assertFalse(InboxReview.explain("Your OTP is 123456").contains("123456"))
        assertTrue(InboxReview.explain("Are you coming?").contains("question"))
    }
    @Test fun localTrends() {
        val r = BriefingRequest.parse("latest trending news in Nepal")!!
        assertTrue(LiveHeadlines.address(r,true).endsWith("geo=NP"))
        assertTrue(LiveHeadlines.address(r,false).contains("gl=NP"))
    }
}
