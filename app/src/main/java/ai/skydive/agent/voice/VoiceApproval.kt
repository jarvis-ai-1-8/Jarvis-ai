package ai.skydive.agent.voice

import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.core.PendingConfirmation
import ai.skydive.agent.service.McpState
import android.app.KeyguardManager
import kotlinx.serialization.json.*

/** Only the final microphone transcript may enter here. Never parse model tool arguments as consent. */
internal object VoiceApproval {
    enum class Intent { SEND, CALL, CANCEL, UNCLEAR }
    data class Decision(val pending: PendingConfirmation, val intent: Intent)
    private val yes = "(?:yes|yeah|haan|han|ha|हाँ|हां|जी हाँ|जी हां)"
    private val send = Regex("""$yes (?:please )?(?:(?:it|ise|इसे|ye|यह|(?:(?:the |ye |यह )?(?:message|sms|msg|मैसेज|मेसेज|संदेश))) )?(?:send|bhej|bhejo|भेज|सेंड|भेजो)(?: it| ise| इसे| the message| this message| message)?(?: now| abhi| अभी)?(?: kar do| kardo| karo| do| कर दो| करदो| करो| दो)?""")
    private val call = Regex("""$yes (?:please )?(?:call|कॉल)(?: now| abhi| अभी)?(?: kar do| kardo| karo| laga do| lagao| लगा दो| लगाओ| कर दो| करदो| करो)?""")
    private val cancel = Regex("""(?:no|nope|no thanks|nahin|nahi|नहीं|cancel|cancel it|cancel (?:the )?(?:message|call)|cancel (?:kar do|kardo|karo)|कैंसल(?: करो| कर दो)?|रद्द(?: करो| कर दो)?|(?:nahi |nahin |नहीं )?(?:(?:message|sms|call|मैसेज|मेसेज|कॉल) )?(?:मत भेजो|मत कॉल करो|मत करो|mat bhejo|mat call karo|mat karo)|(?:call|कॉल) (?:mat karo|मत करो)|(?:message|sms|मैसेज|मेसेज) (?:mat bhejo|मत भेजो)|don't (?:send|call)(?: it| the message| this message| them)?|do not (?:send|call)(?: it| the message| this message| them)?)""")
    private val bare = Regex("""$yes|okay|ok|confirm|कर दो|kar do""")
    fun parse(raw: String): Intent? {
        if (raw.length > 96) return null
        val text = JarvisPlan.command(
            raw.trim().lowercase().replace('’', '\'').replace(Regex("""[,!।.\s]+"""), " ").trim()
        )
        return when {
            cancel.matches(text) -> Intent.CANCEL
            send.matches(text) -> Intent.SEND
            call.matches(text) -> Intent.CALL
            bare.matches(text) -> Intent.UNCLEAR
            else -> null
        }
    }

    fun capture(text: String): Decision? {
        val pending = McpState.pendingConfirmation.value ?: return null
        return parse(text)?.let { Decision(pending,it) }
    }

    internal fun matches(decision: Decision): Boolean {
        val p = decision.pending
        val args = p.confirmedArgs
        if (p.isDestructive || (args["confirmed"] as? JsonPrimitive)?.booleanOrNull != true) return false
        fun field(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        fun number(key: String) = Regex("""\+?[0-9]{7,15}""").matches(field(key).replace(Regex("""[- ()]"""),""))
        return when (p.toolName) {
            "whatsapp_message" -> decision.intent == Intent.SEND && number("contact_or_number") &&
                field("message").isNotBlank() && (args["send_now"] as? JsonPrimitive)?.booleanOrNull == true &&
                p.confirmLabel == "Send on WhatsApp"
            "send_sms" -> decision.intent == Intent.SEND && number("number") && field("message").isNotBlank() &&
                p.confirmLabel == "Send SMS"
            "call_contact" -> decision.intent == Intent.CALL && number("query_or_number") && p.confirmLabel == "Call Now"
            else -> false
        }
    }

    fun execute(decision: Decision, backend: PhoneAgentBackend?, current: () -> Boolean): String {
        val pending = decision.pending
        if (!current() || McpState.callMuted.value || JarvisPolicy.sleeping) return "Stopped."
        if (decision.intent == Intent.CANCEL) return if (McpState.consumeConfirmation(pending)) "Cancelled." else "That request changed."
        if (!matches(decision)) return "Please check the pending action on your phone."
        if (backend == null || StandaloneTools.blocked() || McpState.mode.value != AgentMode.ACT ||
            backend.context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return "Unlock your phone and resume Act mode first."
        if (!current() || !McpState.consumeConfirmation(pending, voice = true)) return "That request expired or changed."
        if (!current()) return "Stopped."
        val res = backend.call(pending.toolName, pending.confirmedArgs)
        return res.payload["detail"]?.jsonPrimitive?.contentOrNull
            ?: res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "The action couldn't be verified."
    }
}
