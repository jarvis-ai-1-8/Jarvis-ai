package ai.skydive.agent.capabilities

import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.core.JarvisPolicy
import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import kotlinx.serialization.json.*

/** Contact shortcuts are local preferences, independent of cloud/chat memory. */
internal object ImportantContacts {
    data class Draft(val alias: String, val number: String)
    private data class Pending(val draft: Draft, val origin: String, val expires: Long, val previous: ContactAliasEntry?)
    private var pending: Pending? = null

    private val validAlias = Regex("""[\p{L}][\p{L}\p{M}' .,-]{0,39}""")
    private val saveEn = Regex("""(?i)(?:save|remember) (?:my )?(.+?)(?:['’]s)?(?: (?:phone )?number)? (?:is|as|=|at) (.+)""")
    private val saveHi = Regex("""(?i)(.+?) (?:ka|का) (?:number|नंबर|नम्बर) (.+?) (?:save karo|save kar do|yaad rakho|सेव करो|सेव कर दो|याद रखो)""")
    private val callEn = Regex("""(?i)(?:please )?(?:call|dial|ring|phone) (?:to )?(?:my )?(.+?)(?: please)?""")
    private val callHi = Regex("""(?i)(.+?) (?:ko|को) (?:call|phone|कॉल|फोन|फ़ोन)(?: (?:karo|kar do|laga do|lagao|करो|कर दो|लगाओ|लगा दो))?""")
    private val consent = setOf("confirm contact","save contact","yes save it","confirm save","सेव करो","संपर्क सेव करो","हाँ सेव करो","haan save karo","save kar do")

    fun number(raw: String): String? {
        if (raw.any { it in "*#;," }) return null
        return SpokenNumberNormalizer.extractPhoneDigits(raw).takeIf { Regex("""\+?[0-9]{7,15}""").matches(it) }
    }

    private fun cleanAlias(raw: String): String =
        ContactsAndCommsHub.stripDisplayDecorations(raw)
            .ifBlank { raw }
            .trim()
            .trim(',', '.')

    fun draft(alias: String, raw: String): Draft? {
        val cleaned = cleanAlias(alias)
        val name = cleaned.takeIf { validAlias.matches(it) && !it.contains(',') } ?: return null
        if (ContactsAndCommsHub.canonicalAliasKey(name).isBlank()) return null
        return Draft(name, number(raw) ?: return null)
    }

    internal fun parseSave(text: String): Draft? {
        val m = saveEn.matchEntire(text) ?: saveHi.matchEntire(text) ?: return null
        return draft(m.groupValues[1], m.groupValues[2])
    }

    fun callAlias(text: String): String? {
        val low = text.trim().lowercase()
        if (low.startsWith("do not ") || low.startsWith("don't ") || low.startsWith("never ")) return null
        val m = callEn.matchEntire(text) ?: callHi.matchEntire(text) ?: return null
        val rawAlias = m.groupValues[1].trim().trim(',', '.')
        val cleaned = cleanAlias(rawAlias)
        return cleaned.takeIf { validAlias.matches(it) }
    }

    fun existing(c: Context, alias: String): ContactAliasEntry? {
        val candidates = buildList {
            val cleaned = cleanAlias(alias)
            add(alias.trim())
            if (cleaned.isNotBlank()) add(cleaned)
            if (',' in cleaned) cleaned.split(',').forEach { add(it.trim().removePrefix("my ").trim()) }
            if (' ' in cleaned) cleaned.split(Regex("""\s+""")).forEach { add(it.trim()) }
        }.filter { it.isNotBlank() }.distinct()
        val all = ContactsAndCommsHub.listAliases(c)
        for (cand in candidates) {
            val key = ContactsAndCommsHub.canonicalAliasKey(cand)
            val hit = all.firstOrNull {
                val entryClean = cleanAlias(it.contactName)
                it.alias == key ||
                    it.contactName.equals(cand, ignoreCase = true) ||
                    entryClean.equals(cand, ignoreCase = true)
            }
            if (hit != null) return hit
        }
        return null
    }

    @Synchronized fun clear() {
        pending = null
    }

    @Synchronized fun handle(context: Context, backend: PhoneAgentBackend, input: String, source: String): String? {
        val text = input.trim().trimEnd('.', '!', '?', '।').replace(Regex("""\s+""")," ")
        val q = text.lowercase().replace(",","")
        val previous = pending?.takeIf { it.origin == source && it.expires >= SystemClock.elapsedRealtime() }
        pending = null
        if (previous != null && q in setOf("no","cancel","cancel contact","नहीं","रद्द करो")) return "Contact not saved."
        val save = parseSave(text)
        val confirm = q in consent && previous != null
        val key = callAlias(text)
        if (confirm || save != null || key != null) {
            if (JarvisPolicy.sleeping || context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false)
                return "Unlock your phone first."
        }
        if (previous != null && confirm) {
            val d = previous.draft
            if (existing(context,d.alias) != previous.previous) return "That contact changed. Please check the number again."
            ContactsAndCommsHub.saveAlias(context,d.alias,d.alias,d.number)
            return "Saved ${d.alias} on this phone. Say “Call ${d.alias}” to use it."
        }
        if (save != null) {
            val old = existing(context,save.alias)
            pending = Pending(save,source,SystemClock.elapsedRealtime()+60_000L,old)
            val verb = if (old == null) "Save" else "Replace the saved number for"
            return "$verb ${save.alias} with ${save.number}? Say “confirm contact” or “cancel”."
        }
        if ((saveEn.matches(text) || saveHi.matches(text)) && text.any(Char::isDigit))
            return "I couldn’t verify that number. Try “Save Mom as” followed by 7 to 15 digits."
        val matched = key?.let { existing(context, it) } ?: return null
        val result = backend.call("call_contact", buildJsonObject {
            put("query_or_number", matched.phoneNumber.ifBlank { matched.alias })
            put("confirmed", false)
        }).payload
        return listOf("prompt","detail","error").firstNotNullOfOrNull {
            (result[it] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        } ?: "I couldn’t open the dialer."
    }
}
