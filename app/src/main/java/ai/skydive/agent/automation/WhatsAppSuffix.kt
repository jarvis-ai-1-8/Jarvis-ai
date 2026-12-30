package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.screen.AccessibilityTreeReader
import ai.skydive.agent.capabilities.SpokenNumberNormalizer
import ai.skydive.agent.screen.VisualTargetResolver

internal object WhatsAppSuffix {
    private val packages = setOf("com.whatsapp","com.whatsapp.w4b")
    private val phone = Regex("""\+?[0-9][0-9 ()\-–.]{5,27}[0-9]""")
    private val excluded = Regex("preview|snippet|message_text|avatar|timestamp|unread|status|receipt|date|badge|subtitle|last_message")
    private val command = Regex("""(?:click|tap|open|kholo|khol|क्लिक|टैप|खोलो|ओपन)""")
    private val allowed = Regex("""(?:jo|jis|jiske|jiska|ke|ka|ki|hai|wala|wali|wale|us|uske|usko|upar|pe|par|mein|me|ko|karo|kar|do|please|on|the|with|in|that|which|is|digits?|last|end|ends|ending|number|no|chat|whatsapp|se|hota|हो|जो|जिसके|जिसका|है|वाला|वाली|वाले|उस|उसके|उसको|ऊपर|पे|पर|में|को|करो|कर|दो|से|के|का|की|नंबर|नम्बर|चैट|लास्ट|अंत|आखिरी|व्हाट्सएप)""")
    private fun ascii(s:String) = s.map { c -> c.digitToIntOrNull()?.digitToChar() ?: c }.joinToString("")
    fun parse(input:String,pkg:String):String? {
        if (pkg !in packages) return null
        val s = ascii(input.lowercase()).replace(Regex("[,!?।.]+")," ").trim()
            .replace(Regex("""(?:kar do|कर दो)$"""),"karo")
        val tokens = s.split(Regex("""\s+"""))
        if (tokens.count(command::matches)!=1 || tokens.none { it in setOf("pe","par","पे","पर","number","no","chat","last","end","ends","ending","चैट","नंबर","नम्बर","लास्ट","अंत","आखिरी","wala","वाला") }) return null
        // Only one continuous number phrase is allowed. Never join two alternatives.
        val indices = tokens.indices.filter { i ->
            val word=tokens[i]
            !command.matches(word) && (!allowed.matches(word) || word=="do" || word=="दो")
        }
        if (indices.isEmpty() || indices.last()-indices.first()+1 != indices.size) return null
        val phrase = indices.joinToString(" ") { tokens[it] }
        return SpokenNumberNormalizer.extractPhoneDigits(phrase).takeIf {
            it.length in 2..15 && it.all(Char::isDigit)
        }
    }

    fun digits(title:String):String? {
        val s = ascii(title).replace(Regex("[\u200e\u200f\u202a-\u202e\u2066-\u2069]"),"").replace('\u00a0',' ').trim()
        if (!phone.matches(s)) return null
        return s.filter(Char::isDigit).takeIf { it.length in 7..15 }
    }

    fun matches(tree:UiTreeSnapshot,suffix:String):List<UiNodeSnapshot> {
        if (tree.foregroundPackage !in packages || tree.nodes.any { it.password }) return emptyList()
        val rows = VoiceNavigation.rows(tree)
        val hits = tree.nodes.filter { n ->
            val id=n.viewIdResourceName.substringAfterLast('/').lowercase()
            !n.password && !n.editable && !n.scrollable && !excluded.containsMatchIn(id) &&
                n.leftPx>=0 && n.rightPx<=tree.screenWidth && n.rightPx>n.leftPx &&
                n.topPx>=tree.screenHeight*.06 && n.bottomPx<=tree.screenHeight*.96 && n.bottomPx>n.topPx &&
                digits(VoiceNavigation.primary(n.label))?.endsWith(suffix)==true &&
                (n in rows || id in setOf("conversations_row_contact_name","conversation_contact_name","contact_name","chat_title","conversation_name") ||
                    rows.any { row -> n.centerY >= row.topPx && n.centerY < row.topPx+(row.bottomPx-row.topPx)*.58 &&
                        (row.label.isBlank() || digits(VoiceNavigation.primary(row.label))==digits(VoiceNavigation.primary(n.label))) })
        }
        // WhatsApp can expose the same title both on the row and on its TextView.
        return hits.sortedBy { it.bottomPx-it.topPx }.fold(mutableListOf()) { out,n ->
            if (out.none { a -> digits(VoiceNavigation.primary(a.label))==digits(VoiceNavigation.primary(n.label)) &&
                    a.centerY>=n.topPx && a.centerY<=n.bottomPx }) out.add(n)
            out
        }
    }

    fun open(svc:Screen,pkg:String,suffix:String,active:()->Boolean):String {
        val window=svc.cursorWindow()?.takeIf { it.first==pkg && pkg in packages } ?: return "Open WhatsApp chats first."
        fun valid()=active() && svc.cursorWindow()==window
        val tree=svc.captureUiTree(300,fullLabels=true,updateActionCache=false)
        if (!valid() || tree.foregroundPackage!=pkg || tree.nodes.any { it.password }) return "Stopped."
        val hits=matches(tree,suffix)
        if (hits.size>1) return "Multiple chats end in $suffix. Say open number ending in, followed by more digits."
        val hit=hits.singleOrNull()
        val point=if (hit!=null) {
            val fresh=svc.captureUiTree(300,fullLabels=true,updateActionCache=false)
            val row=matches(fresh,suffix).singleOrNull()
            if (row==null || digits(VoiceNavigation.primary(row.label))!=digits(VoiceNavigation.primary(hit.label))) return "Chat list moved. Repeat the last digits."
            row.centerX to row.centerY
        } else {
            val snap=AccessibilityTreeReader.readSnapshot(svc) ?: return "Cannot read WhatsApp chats."
            if (snap.packageName!=pkg || !valid()) return "Stopped."
            val ocr=VisualTargetResolver.findTextTarget(svc,snap,suffix,phoneSuffix=true,stillValid=::valid)
                ?: return "No unique visible WhatsApp number ending in $suffix. Say more digits or scroll down."
            ocr.displayX to ocr.displayY
        }
        if (!valid()) return "Stopped."
        val result=svc.tapPointVerified(point.first,point.second,"Chat ending in $suffix",cursorGuard=::valid)
        return if (result.ok) "Tapped chat ending in $suffix." else result.detail
    }
}
