package ai.skydive.agent

import ai.skydive.agent.capabilities.ContactMatch
import ai.skydive.agent.voice.VoiceOrder
import org.junit.Assert.*
import org.junit.Test

class VoiceOrderTest {
    private fun contact(name: String, number: String, matchedBy: String = "contacts") =
        ContactMatch(name = name, number = number, normalizedNumber = number.filter(Char::isDigit), matchedBy = matchedBy)

    @Test fun parsesDirectWhatsAppMessagesAcrossLanguages() {
        assertEquals(VoiceOrder.Message("Rahul", "हाय"), VoiceOrder.message("Rahul को WhatsApp पे हाय भेज दो"))
        assertEquals(VoiceOrder.Message("Rahul", "हाय"), VoiceOrder.message("WhatsApp पे Rahul को हाय भेज दो"))
        assertEquals(VoiceOrder.Message("Rahul", "hi"), VoiceOrder.message("Rahul ko WhatsApp pe hi bhej do please"))
        assertEquals(VoiceOrder.Message("Rahul", "hi"), VoiceOrder.message("Rahul को व्हाट्सऐप पर hi send कर दो प्लीज़"))
        assertEquals(VoiceOrder.Message("Rahul", "hi"), VoiceOrder.message("Send hi to Rahul on WhatsApp"))
        assertEquals(VoiceOrder.Message("Rahul", "hi"), VoiceOrder.message("Send hi to Rahul on WhatsApp, please"))
        assertEquals(VoiceOrder.Message("Rahul", "hi"), VoiceOrder.message("Send a message saying hi to Rahul on WhatsApp"))
        assertEquals(VoiceOrder.Message("Rahul", "hello there"), VoiceOrder.message("Send \"hello there\" to Rahul on WhatsApp"))
        assertEquals(VoiceOrder.Message("Rahul", "see you at 5"), VoiceOrder.message("On WhatsApp send see you at 5 to Rahul please"))
        assertEquals(VoiceOrder.Message("Rahul", "I am outside"), VoiceOrder.message("Message Rahul on WhatsApp saying I am outside"))
        assertEquals(VoiceOrder.Message("Rahul", "I am coming"), VoiceOrder.message("Text Rahul via WhatsApp that I am coming"))
        assertEquals(VoiceOrder.Message("+91 98765 43210", "hello"), VoiceOrder.message("Send hello to +91 98765 43210 on WhatsApp"))
    }

    @Test fun parsesDirectCallsAcrossLanguages() {
        assertEquals("Toshbri", VoiceOrder.callTarget("Call Toshbri"))
        assertEquals("Toshbri", VoiceOrder.callTarget("Please call Toshbri"))
        assertEquals("Toshbri", VoiceOrder.callTarget("Call Toshbri, please"))
        assertEquals("Toshbri", VoiceOrder.callTarget("Hey Jarvis, call to Toshbri."))
        assertEquals("Mom", VoiceOrder.callTarget("Call my Mom"))
        assertEquals("Toshbri", VoiceOrder.callTarget("Toshbri को कॉल करो"))
        assertEquals("Toshbri", VoiceOrder.callTarget("Toshbri को फोन लगा दो प्लीज़"))
        assertEquals("Toshbri", VoiceOrder.callTarget("Toshbri ko call kar do please"))
        assertEquals("+91 98765 43210", VoiceOrder.callTarget("Call +91 98765 43210"))
    }

    @Test fun rejectsNegatedAmbiguousAndMultiStepOrders() {
        for (bad in listOf(
            "Don't send hi to Rahul on WhatsApp",
            "Do not send hi to Rahul on WhatsApp",
            "Draft hi to Rahul on WhatsApp",
            "Rahul को WhatsApp पे हाय मत भेजो",
            "Rahul ko WhatsApp pe hi nahi bhej do",
            "Send hi to Rahul on WhatsApp and then call Mom",
            "Send hi to him on WhatsApp",
            "Send hi to Rahul tomorrow on WhatsApp",
            "Open WhatsApp and send hi to Rahul",
            "Send hi or bye to Rahul on WhatsApp"
        )) {
            assertNull(bad, VoiceOrder.message(bad))
        }
        for (bad in listOf(
            "Don't call Toshbri",
            "Never call Toshbri",
            "Cancel call Toshbri",
            "Rahul को कॉल मत करो",
            "Call Rahul or Amit",
            "Call Rahul and then call Mom",
            "Call him",
            "Call someone",
            "Call Rahul later",
            "Call Rahul tomorrow"
        )) {
            assertNull(bad, VoiceOrder.callTarget(bad))
        }
    }

    @Test fun exactMatchRequiresSingleUnambiguousValidContact() {
        val rahul = contact("Rahul", "+91 98765 43210")
        val rahulWork = contact("Rahul Work", "+91 98765 43211")
        assertEquals(rahul, VoiceOrder.exact("Rahul", listOf(rahul, rahulWork)))
        assertEquals(rahul, VoiceOrder.exact("rahul", listOf(rahul, contact("Rahul ❤️", "+919876543210"))))

        // Two distinct contacts sharing the same exact name must require confirmation.
        assertNull(VoiceOrder.exact("Rahul", listOf(rahul, contact("Rahul", "+91 98765 43299"))))

        // Partial match alone never authorizes direct send/call.
        assertNull(VoiceOrder.exact("Rahul", listOf(rahulWork)))

        // Saved relationship alias resolves canonically.
        val mom = contact("Maa", "2025550123", matchedBy = "saved_alias:mother")
        assertEquals(mom, VoiceOrder.exact("Mom", listOf(mom)))
        assertEquals(mom, VoiceOrder.exact("माँ", listOf(mom)))

        // Direct phone number matches formatted contact number.
        assertEquals(rahul, VoiceOrder.exact("+919876543210", listOf(rahul)))

        // Truncated 20+ match list fails closed.
        val twenty = (1..20).map { contact("Rahul $it", "+9198765432${it.toString().padStart(2, '0')}") }
        assertNull(VoiceOrder.exact("Rahul 1", twenty))

        // Invalid short number fails closed.
        assertNull(VoiceOrder.exact("Rahul", listOf(contact("Rahul", "12345"))))
    }

    @Test fun sameRecipientMatchesCaseAndPhoneDigits() {
        assertTrue(VoiceOrder.sameRecipient("Toshbri", "toshbri"))
        assertTrue(VoiceOrder.sameRecipient("+91 98765 43210", "+919876543210"))
        assertFalse(VoiceOrder.sameRecipient("Rahul", "Rahul Work"))
        assertFalse(VoiceOrder.sameRecipient("", "Rahul"))
    }

    @Test fun hindiCallsResolveOnlyOneNumber() {
        val papa = contact("Papa", "2025550135")
        assertEquals("पापा",VoiceOrder.callTarget("पापा को phone लगाओ।"))
        assertEquals("पापा",VoiceOrder.callTarget("पापा को फ़ोन लगा दो"))
        assertEquals("2025550135",VoiceOrder.callTarget("इस नंबर पर कॉल करो 2025550135"))
        assertEquals("2025550135",VoiceOrder.callTarget("2025550135 पर phone लगाओ"))
        assertEquals(papa,VoiceOrder.exact("पापा",listOf(papa)))
        assertNull(VoiceOrder.exact("पापा",listOf(papa,contact("Dad","2025550136"))))
        assertNull(VoiceOrder.exact("पापा",listOf(contact("Papa Office","2025550136"))))
    }
}
