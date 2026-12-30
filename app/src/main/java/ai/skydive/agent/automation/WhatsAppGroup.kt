package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.UiTreeSnapshot

internal object WhatsAppGroup {
    data class Request(val name:String, val body:String)
    private val open = Regex("""(?i)(?:whats ?app (?:pe|par) click karo[, ]+)?([\p{L}\p{M}\d ._-]{1,60}?) (?:group|ग्रुप) (?:ko |को )?(?:open karo|kholo|खोलो|ओपन करो)""")
    private val send = Regex("""(?i)(?:whats ?app (?:pe|par) |व्हाट्सएप पर )?([\p{L}\p{M}\d ._-]{1,60}?) (?:group|ग्रुप) (?:mein|me|pe|par|में|पर) (.+?) (?:message |मैसेज )?(?:send kar do|send karo|bhej do|भेज दो|भेजो)""")
    private val reject = Regex("""(?i)(?:^| )(?:mat|nahi|नहीं|मत|cancel|never|not|then|aur|and|फिर|और)(?: |$)""")
    fun parse(raw:String):Request? {
        val text = ai.skydive.agent.voice.JarvisPlan.command(raw).trim().trimEnd('.','!','।')
        if (reject.containsMatchIn(text)) return null
        val m = open.matchEntire(text) ?: send.matchEntire(text) ?: return null
        val body = m.groupValues.getOrNull(2)?.trim()?.trim('"','“','”').orEmpty()
        if (m.groupValues.size == 3 && body.length !in 1..800) return null
        return Request(m.groupValues[1].trim(),body)
    }

    private val group = Regex("""(?i)(?<![\p{L}\d])(?:group|participants?|members?|ग्रुप|सदस्य|समूह)(?![\p{L}\d])""")
    fun composer(t:UiTreeSnapshot,pkg:String,name:String):ai.skydive.agent.accessibility.UiNodeSnapshot? {
        if (pkg !in setOf("com.whatsapp","com.whatsapp.w4b") || t.foregroundPackage != pkg || t.nodes.any { it.password }) return null
        val header = t.nodes.filter { !it.editable && it.topPx >= 0 && it.bottomPx <= t.screenHeight*.24f && it.rightPx>0 && it.leftPx<t.screenWidth }
        if (header.count { it.label.trim().equals(name,true) } != 1 ||
            header.none { group.containsMatchIn(it.viewIdResourceName.substringAfterLast('/')+" "+it.hint+" "+it.label.takeUnless { l -> l.equals(name,true) }.orEmpty()) }) return null
        return t.nodes.singleOrNull { it.editable && it.topPx>t.screenHeight*.35f && it.viewIdResourceName.substringAfterLast('/')=="entry" }
    }
}
