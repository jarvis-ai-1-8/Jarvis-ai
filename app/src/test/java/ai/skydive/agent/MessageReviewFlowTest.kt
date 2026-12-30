package ai.skydive.agent

import ai.skydive.agent.brain.InboxReview
import ai.skydive.agent.automation.ScreenCommands
import org.junit.Assert.*
import org.junit.Test

class MessageReviewFlowTest {
    @Test fun scopesReadingToAppAndSender() {
        assertTrue(InboxReview.requested("Read new Messenger messages"))
        assertTrue(InboxReview.requested("Read messages from Sandeep on WhatsApp"))
        assertEquals("Sandeep", InboxReview.sender("Read messages from Sandeep on WhatsApp"))
        assertEquals("John Smith",InboxReview.sender("Read John Smith’s Messenger messages"))
        assertEquals("Yuras", InboxReview.sender("WhatsApp par Yuras ke messages padho"))
        assertEquals("संदीप", InboxReview.sender("संदीप ने क्या मैसेज भेजा?"))
        assertFalse(InboxReview.requested("Don't read my Messenger messages"))
        assertFalse(InboxReview.requested("Write a new WhatsApp message"))
    }

    @Test fun suggestionsNeverBecomeDictatedText() {
        for (q in listOf("Suggest a reply", "What should I reply?", "क्या जवाब दूँ?", "kya reply karu")) {
            assertTrue(InboxReview.wantsSuggestion(q))
            assertEquals("",InboxReview.replyBody(q))
        }
        assertNull(InboxReview.draftFor("The OTP is 314159",false))
        assertTrue(InboxReview.draftFor("Can we meet?",false)!!.contains("time"))
        assertEquals("अभी आता हूँ",InboxReview.replyBody("उसको जवाब दो कि अभी आता हूँ"))
        assertEquals("See you!",InboxReview.replyBody("usko reply karo ki See you!"))
        assertEquals("",InboxReview.replyBody("don't reply him"))
    }

    @Test fun visibleChatRequiresMatchingHeaderAndPrivateFieldsAreExcluded() {
        fun node(label:String,y:Int,id:String)=ai.skydive.agent.accessibility.UiNodeSnapshot(
            "#$y",label,"","TextView",id,20,y,200,y+50,.1f,.5f,false,false,false,false,false,false)
        val nodes=listOf(node("Sandeep",80,"header"),node("Hello",450,"id/message_text"),
            node("Secret",640,"id/message_text").copy(password=true),node("Draft",1480,"entry").copy(editable=true))
        val tree=ai.skydive.agent.accessibility.UiTreeSnapshot(1L,"com.whatsapp",1080,2000,0L,nodes)
        assertEquals(listOf("Hello"),ScreenCommands.visibleChatMessages(tree,"Sandeep"))
        assertTrue(ScreenCommands.visibleChatMessages(tree,"Sand").isEmpty())
        assertTrue(ScreenCommands.visibleChatMessages(tree.copy(nodes=nodes.dropLast(1)),"Sandeep").isEmpty())
    }

    @Test fun visibleChatCommandPreservesDictation() {
        val order=ScreenCommands.chatInstruction("Click Sandeep aur message karo At 5, okay?", "com.whatsapp")!!
        assertEquals("Sandeep",order.recipient)
        assertEquals("At 5, okay?",order.messageText)
        assertNull(ScreenCommands.chatInstruction("Click Sandeep and message hi","com.example.unrelated"))
    }
}
