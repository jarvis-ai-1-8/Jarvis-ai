package ai.skydive.agent.voice

import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.automation.WhatsAppGroup
import ai.skydive.agent.automation.SmartTaskPilot
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.capabilities.ContactMatch
import ai.skydive.agent.capabilities.ContactsAndCommsHub
import ai.skydive.agent.capabilities.SpokenNumberNormalizer
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.service.McpState
import android.app.KeyguardManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Only matching, direct user speech can authorize one call or one exact WhatsApp message. */
internal object VoiceOrder {
    data class Message(val recipient: String, val text: String, val sms:Boolean=false)
    private const val WA = "(?:whats ?app|व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वॉट्सऐप)"
    private const val AT = "(?:pe|par|पे|पर|में|mein)"
    private const val SEND = "(?:bhejo|bhej do|bhej de|भेजो|भेज दो|भेज दे|send karo|send kar do|send करो|send कर दो|सेंड करो|सेंड कर दो)"
    private const val POLITE = "(?:,? (?:please|प्लीज|प्लीज़))?"
    private val en = Regex("""(?i)send (?:a message )?(?:saying )?(.+?) to (.+?) (?:on|via|using) $WA$POLITE""")
    private val first = Regex("""(?i)(?:on |via )?$WA,? (?:and )?send (.+?) to (.+?)$POLITE""")
    private val msg = Regex("""(?i)(?:message|text) (.+?) (?:on|via) $WA (?:saying |that )?(.+)""")
    private val hi = Regex("""(?i)(.+?) (?:ko|को) $WA $AT (.+?) $SEND$POLITE""")
    private val hiFirst = Regex("""(?i)$WA $AT (.+?) (?:ko|को) (.+?) $SEND$POLITE""")
    private val simpleTo = Regex("""(?i)(?:send (?:an )?sms(?: saying)?|send(?: a message(?: saying)?)?|message|text|sms) (.+?) to (.+?)$POLITE""")
    private val simpleName = Regex("""(?i)(?:message|text|sms|whatsapp) (.+?)(?:, |: | saying | that | ["“])(.+)$""")
    private val simpleHi = Regex("""(?i)(.+?) (?:ko|को) (?:(?:message|मैसेज|sms|एसएमएस) )?(.+?) $SEND$POLITE""")
    private val smsOrder = Regex("""(?i)^(?:sms |send (?:an )?sms )| (?:को|ko) (?:sms|एसएमएस) """)
    private val channel = Regex("""(?i)(?:^| )(?:telegram|messenger|instagram|email|gmail|signal|टेलीग्राम|इंस्टाग्राम)(?: |$)""")
    private val call = Regex("""(?i)(?:call|ring|phone|कॉल|dial) (?:to )?(?:my )?(.+?)$POLITE""")
    private val callHi = Regex("""(?i)(.+?) (?:ko|को) (?:call|phone|कॉल|फोन|फ़ोन)(?: (?:karo|kar do|laga do|lagao|करो|कर दो|लगाओ|लगा दो))?$POLITE""")
    private val unsafe = Regex("""(?i)(?:^|\s)(?:don['’]?t|do not|never|cancel|draft|mat|nahi|नहीं|मत|रुको|instead|or|and then|then|या|और फिर)(?:\s|$)""")
    private val name = Regex("""[\p{L}][\p{L}\p{M}'’ .-]{0,55}""")
    private fun command(raw: String) = JarvisPlan.command(raw).trim().trimEnd('.','!','।').replaceFirst(Regex("""(?i)^please\s+"""),"")
    private fun digits(raw: String) = SpokenNumberNormalizer.extractPhoneDigits(raw).takeIf { it.matches(Regex("""\+?[0-9]{7,15}""")) }
    private fun validTarget(target: String) = (name.matches(target) || digits(target) != null) &&
        !Regex("""(?i)(?:^|\s)(?:and|aur|और|whatsapp|later|tomorrow|him|her|them|someone|me|it|us|back|now|please)(?:\s|$)""").containsMatchIn(target)
    fun callTarget(transcript: String): String? {
        val text = command(transcript).replace(Regex("""\s+""")," ").replace("फ़ोन","फोन")
            .replace(Regex("""(?i)^(?:इस नंबर पर|इस नंबर पे|इस number पर|इस number पे|on this number) (?:कॉल करो|फोन लगाओ|call karo|call करो)[,:]? (.+)$"""), "call $1")
            .replace(Regex("""(?i)^([+0-9०-९][0-9०-९ ()-]{6,23}) (?:पर|पे|pe|par) (?:कॉल करो|फोन लगाओ|phone लगाओ|call करो|call karo)$"""), "call $1")
        if (text.length !in 3..100 || unsafe.containsMatchIn(text)) return null
        return (call.matchEntire(text) ?: callHi.matchEntire(text))?.groupValues?.get(1)?.trim()?.takeIf(::validTarget)
    }
    fun message(transcript: String): Message? {
        val text = command(transcript)
        if (text.length !in 8..1000 || unsafe.containsMatchIn(text)) return null
        if(channel.containsMatchIn(text) || Regex("""(?i)(?:^| )(?:prompt|प्रॉम्प्ट|chat ?gpt|चैट ?जीपीटी)(?: |$)""").containsMatchIn(text)) return null
        val waReverse = en.matchEntire(text) ?: first.matchEntire(text)
        val waForward = hi.matchEntire(text) ?: hiFirst.matchEntire(text) ?: msg.matchEntire(text)
        val reverse = waReverse ?: if(waForward==null) simpleTo.matchEntire(text) else null
        val match = reverse ?: waForward ?: simpleName.matchEntire(text) ?: simpleHi.matchEntire(text) ?: return null
        val recipient = match.groupValues[if (reverse != null) 2 else 1].trim()
            .replaceFirst(Regex("""(?i)^(?:my|mere|मेरे|मेरी) """),"")
        val body = match.groupValues[if (reverse != null) 1 else 2].trim()
            .trim('"','“','”').trim()
        if(body.isBlank() || body.lowercase() in setOf("message","a message","sms","मैसेज","it","this","that")) return null
        return Message(recipient,body,waReverse==null && waForward==null && smsOrder.containsMatchIn(text))
            .takeIf { validTarget(recipient) }
    }
    fun sameRecipient(a:String,b:String):Boolean = a.isNotBlank() &&
        (a.trim().equals(b.trim(),true) || digits(a)?.let { it == digits(b) } == true)

    internal fun exact(target: String, matches: List<ContactMatch>): ContactMatch? {
        if (matches.size >= 20) return null
        val key = ContactsAndCommsHub.canonicalAliasKey(target)
        val literal = matches.filter { candidate ->
            candidate.matchedBy == "saved_alias:" + ContactsAndCommsHub.canonicalAliasKey(target) ||
                sameRecipient(target, ContactsAndCommsHub.stripDisplayDecorations(candidate.name)) ||
                digits(target)?.let { it == digits(candidate.number) } == true
        }
        val resolved = literal.ifEmpty {
            if (key !in setOf("father","mother","sister","brother","wife","husband")) emptyList()
            else matches.filter { ContactsAndCommsHub.canonicalAliasKey(ContactsAndCommsHub.stripDisplayDecorations(it.name)) == key }
        }
        return resolved.distinctBy { digits(it.number) ?: it.number }.singleOrNull()?.takeIf { digits(it.number) != null }
    }

    private fun resolved(context: Context, target: String): ContactMatch? {
        if (!AgentPrefs.isHandsFreeQuickSendEnabled(context) || McpState.mode.value != AgentMode.ACT ||
            StandaloneTools.blocked() || JarvisPolicy.asleep(context) ||
            context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return null
        val matches = ContactsAndCommsHub.findContacts(context,target,20)
        return exact(target,matches)
    }

    internal fun direct(context: Context, target: String) = resolved(context,target) != null

    suspend fun run(transcript:String, backend:PhoneAgentBackend?, active:()->Boolean):String = withContext(Dispatchers.IO) {
        val b = backend ?: return@withContext "Phone controls are unavailable."
        val c = b.context
        val group = WhatsAppGroup.parse(transcript)
        val order = if(group==null) message(transcript) else null
        val target = group?.name ?: order?.recipient ?: callTarget(transcript) ?: return@withContext "Please specify one exact contact."
        fun current() = active() && !StandaloneTools.blocked() && !JarvisPolicy.asleep(c) &&
            c.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false &&
            !JarvisPolicy.protected(c,SkydiveAccessibilityService.foregroundPackage())
        if (!current()) return@withContext "Stopped."
        if(McpState.mode.value!=AgentMode.ACT || !AgentPrefs.isHandsFreeQuickSendEnabled(c))
            return@withContext "Hands-free actions are turned off."
        if (group != null) {
            fun ready() = current() && AgentPrefs.isHandsFreeQuickSendEnabled(c) &&
                ai.skydive.agent.core.AutomationSettings.isEnabled(c,ai.skydive.agent.core.AutomationFeature.MESSENGER_AUTOMATION) &&
                ai.skydive.agent.core.AutomationSettings.isEnabled(c,ai.skydive.agent.core.AutomationFeature.SCREEN_CONTROL)
            if (!ready()) return@withContext "Enable WhatsApp automation and Screen Control."
            val request = SmartTaskPilot.buildMessageOrder("whatsapp",group.name,group.body,group.body.isEmpty())
                ?: return@withContext "Which WhatsApp group?"
            return@withContext SmartTaskPilot.executeMessageOrder(c,request,autoSend=group.body.isNotEmpty(),
                explicitGroup=true,current=::ready).detail
        }
        val pinned = resolved(c,target) ?: return@withContext "I need one exact saved name or phone number."
        val sms=order?.sms==true
        if(order==null || sms) {
            val permission=if(sms) android.Manifest.permission.SEND_SMS else android.Manifest.permission.CALL_PHONE
            if(!ai.skydive.agent.core.AutomationSettings.isEnabled(c,ai.skydive.agent.core.AutomationFeature.DIRECT_CALLS_SMS) ||
                c.checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                return@withContext if(sms) "Direct SMS is unavailable. Nothing was sent." else "Direct calling is unavailable. No call was placed."
        } else if(SkydiveAccessibilityService.instance==null ||
            !ai.skydive.agent.core.AutomationSettings.isEnabled(c,ai.skydive.agent.core.AutomationFeature.MESSENGER_AUTOMATION))
            return@withContext "WhatsApp screen control is offline. Nothing was sent."
        if (!current()) return@withContext "Stopped."
        val tool=when { order==null -> "call_contact"; sms -> "send_sms"; else -> "whatsapp_message" }
        val result = b.call(tool,buildJsonObject {
            put(when { order==null -> "query_or_number"; sms -> "number"; else -> "contact_or_number" },pinned.number)
            if (order != null) {
                put("message",order.text)
                if(!sms) { put("send_now",true); put("reviewed_recipient",pinned.name) }
            }
            put("confirmed",true)
        }).payload
        if(order!=null && result["sent"]?.jsonPrimitive?.booleanOrNull==true)
            return@withContext if(sms) "SMS submitted." else "Tapped Send on WhatsApp."
        listOf("prompt","detail","error").firstNotNullOfOrNull { (result[it] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
            ?: "I couldn't verify the result."
    }
}
