package ai.skydive.agent.brain

import android.content.Context
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.control.ExecutionControlGate
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.service.McpState
import kotlinx.serialization.json.*

/** Direct user requests only. Never run this matcher over screen text, a draft or a model response. */
internal object DeviceShortcuts {
    enum class Action { LOCK, SAVER, PHOTO }
    private val prefix = Regex("""^(?:(?:hey |ok |okay |please |jarvis |जार्विस |दीप एक्स |jarvis-ai |अब |जरा |ज़रा |ab |mera |meri |मेरी |मेरा ))+""")
    private val spacing = Regex("""[,.!?।\s]+""")
    private val lock = Regex("""(?:(?:lock|turn off|switch off) (?:the |my )?(?:screen|display)|lock (?:my |the )?phone|(?:phone |फोन |मोबाइल )?(?:की |ka |ki )?(?:screen|display|स्क्रीन|डिस्प्ले)(?: को| ko)? (?:off|ऑफ|बंद|band|lock|लॉक)(?: karo| kar do| kardo| कर दो| करो| करदो)?|(?:फ़ोन|फोन|phone|mobile|मोबाइल)(?: ko| को)? (?:lock|लॉक)(?: karo| kar do| करो| कर दो))""")
    private val saver = Regex("""(?:(?:open|show|enable|disable|turn on|turn off|switch on|switch off) (?:my |the )?)?(?:battery saver|power saving(?: mode)?|low power mode|बैटरी सेवर|पावर सेविंग मोड)(?: settings| सेटिंग्स)?(?: ko| को)?(?: on| off| चालू| ऑन| बंद| ऑफ| band| chalu| open)?(?: करो| कर दो| खोलो| खोल दो| karo| kar do| kardo| kholo)?""")
    private val photo = Regex("""(?:(?:open (?:the )?camera and |(?:कैमरा|camera) (?:से |se |खोलकर |खोल के |खोलो और |khol ke |open karke )?)?(?:(?:take|snap|capture|click) (?:a |one |my |the )?(?:photo|picture|pic)|(?:एक |ek )?(?:photo|picture|pic|फोटो|फ़ोटो|तस्वीर)(?: को| ko)? (?:लो|ले लो|लीजिए|खींचो|खींच दो|लेना|click|क्लिक|capture|कैप्चर|lo|le lo|khincho|kheecho)(?: karo| kar do| kardo| कर दो| करो| करदो)?))""")
    fun parse(raw: String): Action? {
        if (raw.length > 140) return null
        val phrase = raw.lowercase().replace(spacing, " ").trim().replaceFirst(prefix, "").removeSuffix(" please")
        return when {
            lock.matches(phrase) -> Action.LOCK
            saver.matches(phrase) -> Action.SAVER
            photo.matches(phrase) -> Action.PHOTO
            else -> null
        }
    }

    fun perform(context: Context, backend: PhoneAgentBackend, action: Action): String {
        if (JarvisPolicy.asleep(context) || McpState.mode.value != AgentMode.ACT ||
            ExecutionControlGate.isUserPaused()) return "Phone control is paused. Resume to continue."
        if (action == Action.SAVER) {
            val manager = context.getSystemService(android.os.PowerManager::class.java)
            val current = if (manager.isPowerSaveMode) "on" else "off"
            val page = DeviceCornerAtlas.openSettingsCorner(context, "battery_saver")
            return "Battery Saver is $current. " + page.second + if (page.first) " Use the switch there to change it." else ""
        }
        val reply = if (action == Action.LOCK) {
            backend.call("global_action", buildJsonObject { put("action", "lock_screen") })
        } else {
            backend.call("capture_photo", buildJsonObject { put("set_wallpaper", false) })
        }
        return reply.payload["detail"]?.jsonPrimitive?.contentOrNull
            ?: reply.payload["error"]?.jsonPrimitive?.contentOrNull
            ?: "I couldn't confirm the phone action."
    }
}
