package ai.skydive.agent

import ai.skydive.agent.core.PendingConfirmation
import ai.skydive.agent.service.McpState
import ai.skydive.agent.voice.VoiceApproval
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceApprovalTest {

    private fun whatsappPending(
        number: String = "+9779800000000",
        message: String = "हाय",
        label: String = "Send on WhatsApp",
        sendNow: Boolean = true,
        confirmed: Boolean = true,
        destructive: Boolean = false
    ) = PendingConfirmation(
        title = "Send \"$message\" to Toshbri ($number) on WhatsApp?",
        detail = "\"$message\"",
        confirmLabel = label,
        isDestructive = destructive,
        toolName = "whatsapp_message",
        confirmedArgs = buildJsonObject {
            put("contact_or_number", number)
            put("reviewed_recipient", "Toshbri")
            put("message", message)
            put("send_now", sendNow)
            put("confirmed", confirmed)
        },
        spokenPrompt = "Send \"$message\" to Toshbri on WhatsApp?"
    )

    private fun smsPending(
        number: String = "+9779800000000",
        message: String = "Hello",
        label: String = "Send SMS",
        confirmed: Boolean = true
    ) = PendingConfirmation(
        title = "Send SMS for Toshbri ($number)?",
        detail = "\"$message\"",
        confirmLabel = label,
        isDestructive = false,
        toolName = "send_sms",
        confirmedArgs = buildJsonObject {
            put("number", number)
            put("message", message)
            put("confirmed", confirmed)
        },
        spokenPrompt = "Send SMS for Toshbri?"
    )

    private fun callPending(
        number: String = "+9779800000000",
        label: String = "Call Now",
        confirmed: Boolean = true
    ) = PendingConfirmation(
        title = "Call Toshbri?",
        detail = number,
        confirmLabel = label,
        isDestructive = false,
        toolName = "call_contact",
        confirmedArgs = buildJsonObject {
            put("query_or_number", number)
            put("confirmed", confirmed)
        },
        spokenPrompt = "Should I call Toshbri?"
    )

    @Test
    fun parseRecognizesSendPhrasesAcrossLanguages() {
        listOf(
            "yes send it",
            "Yes, send the message!",
            "yes please send it now",
            "हाँ भेज दो",
            "हां भेजो",
            "जी हाँ, मैसेज भेज दो।",
            "हाँ इसे भेज दो",
            "haan bhej do",
            "haan message bhej do",
            "Jarvis, yes send it!",
            "जार्विस, हाँ भेज दो"
        ).forEach { phrase ->
            assertEquals(phrase, VoiceApproval.Intent.SEND, VoiceApproval.parse(phrase))
        }
    }

    @Test
    fun parseRecognizesCallPhrasesAcrossLanguages() {
        listOf(
            "yes call now",
            "yes please call",
            "हाँ कॉल कर दो",
            "हाँ कॉल लगा दो",
            "haan call kar do",
            "haan call karo",
            "Jarvis, haan call kar do!"
        ).forEach { phrase ->
            assertEquals(phrase, VoiceApproval.Intent.CALL, VoiceApproval.parse(phrase))
        }
    }

    @Test
    fun parseRecognizesCancelPhrasesIncludingCurlyApostrophe() {
        listOf(
            "no",
            "nope",
            "no thanks",
            "nahi",
            "नहीं",
            "cancel",
            "cancel it",
            "cancel the message",
            "cancel the call",
            "cancel kar do",
            "रद्द करो",
            "कैंसल करो",
            "मत भेजो",
            "मत करो",
            "कॉल मत करो",
            "मैसेज मत भेजो",
            "nahi mat bhejo",
            "don't send",
            "don’t send",
            "do not send it",
            "don't call",
            "do not call"
        ).forEach { phrase ->
            assertEquals(phrase, VoiceApproval.Intent.CANCEL, VoiceApproval.parse(phrase))
        }
    }

    @Test
    fun parseTreatsBareConfirmationsAsUnclear() {
        listOf(
            "yes",
            "Yes!",
            "yeah",
            "haan",
            "han",
            "ha",
            "हाँ",
            "हां",
            "ok",
            "okay",
            "confirm",
            "kar do",
            "कर दो"
        ).forEach { phrase ->
            assertEquals(phrase, VoiceApproval.Intent.UNCLEAR, VoiceApproval.parse(phrase))
        }
    }

    @Test
    fun parseRejectsQuestionsUnrelatedTextAndLongStrings() {
        listOf(
            "",
            "what time is it",
            "yes send it?",
            "should I send it?",
            "maybe send it",
            "please send",
            "can you call mom",
            "no send it",
            "a".repeat(97)
        ).forEach { phrase ->
            assertNull(phrase, VoiceApproval.parse(phrase))
        }
    }

    @Test
    fun matchesAcceptsExactValidPendingRequests() {
        assertTrue(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(), VoiceApproval.Intent.SEND)))
        assertTrue(VoiceApproval.matches(VoiceApproval.Decision(smsPending(), VoiceApproval.Intent.SEND)))
        assertTrue(VoiceApproval.matches(VoiceApproval.Decision(callPending(), VoiceApproval.Intent.CALL)))
        assertTrue(
            VoiceApproval.matches(
                VoiceApproval.Decision(whatsappPending(number = "+977 980-000-0000"), VoiceApproval.Intent.SEND)
            )
        )
    }

    @Test
    fun matchesRejectsMismatchedToolLabelNumberFlagsAndNonPrimitives() {
        // Mismatched intent
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(), VoiceApproval.Intent.CALL)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(), VoiceApproval.Intent.UNCLEAR)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(smsPending(), VoiceApproval.Intent.CALL)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(callPending(), VoiceApproval.Intent.SEND)))

        // Mismatched confirmLabel (including legacy "Open draft")
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(label = "Open draft"), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(label = "Send SMS"), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(smsPending(label = "Open draft"), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(callPending(label = "Dial"), VoiceApproval.Intent.CALL)))

        // Invalid / ambiguous numbers
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(number = "Toshbri"), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(smsPending(number = "12345"), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(callPending(number = "+1234567890123456"), VoiceApproval.Intent.CALL)))

        // Blank message, missing send_now, unconfirmed, or destructive
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(message = "   "), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(smsPending(message = ""), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(sendNow = false), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(confirmed = false), VoiceApproval.Intent.SEND)))
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(whatsappPending(destructive = true), VoiceApproval.Intent.SEND)))

        // Unknown tool
        val unknown = callPending().copy(toolName = "delete_file")
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(unknown, VoiceApproval.Intent.CALL)))

        // Non-primitive JSON value must fail closed without throwing
        val malformed = whatsappPending().copy(
            confirmedArgs = buildJsonObject {
                put("contact_or_number", buildJsonArray { add("+9779800000000") })
                put("message", "hi")
                put("send_now", true)
                put("confirmed", true)
            }
        )
        assertFalse(VoiceApproval.matches(VoiceApproval.Decision(malformed, VoiceApproval.Intent.SEND)))
    }

    @Test
    fun captureAndCancelConsumePendingConfirmationOnce() {
        McpState.resetForTest()
        try {
            assertNull(VoiceApproval.capture("yes send it"))
            val pending = whatsappPending()
            McpState.requestConfirmation(pending)

            assertNull(VoiceApproval.capture("what's the weather"))
            val captured = VoiceApproval.capture("मत भेजो")
            assertNotNull(captured)
            assertSame(pending, captured!!.pending)
            assertEquals(VoiceApproval.Intent.CANCEL, captured.intent)

            assertEquals("Cancelled.", VoiceApproval.execute(captured, backend = null) { true })
            assertNull(McpState.pendingConfirmation.value)
            assertEquals("That request changed.", VoiceApproval.execute(captured, backend = null) { true })
        } finally {
            McpState.resetForTest()
        }
    }

    @Test
    fun executeRejectsUnclearBareYesAndMissingBackend() {
        McpState.resetForTest()
        try {
            val pending = whatsappPending()
            McpState.requestConfirmation(pending)

            val unclear = VoiceApproval.capture("yes")!!
            assertEquals("Please check the pending action on your phone.", VoiceApproval.execute(unclear, backend = null) { true })
            // Unclear answer must NOT consume the pending confirmation.
            assertSame(pending, McpState.pendingConfirmation.value)

            val send = VoiceApproval.capture("हाँ भेज दो")!!
            assertEquals("Unlock your phone and resume Act mode first.", VoiceApproval.execute(send, backend = null) { true })
            assertSame(pending, McpState.pendingConfirmation.value)
        } finally {
            McpState.resetForTest()
        }
    }
}
