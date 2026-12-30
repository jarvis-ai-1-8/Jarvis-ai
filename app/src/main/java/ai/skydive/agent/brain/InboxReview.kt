package ai.skydive.agent.brain

import android.app.KeyguardManager
import android.app.Notification
import android.content.Context
import ai.skydive.agent.core.*
import ai.skydive.agent.service.SkydiveNotificationService
import ai.skydive.agent.vision.LiveScreenMemoryEngine
import ai.skydive.agent.accessibility.SkydiveAccessibilityService

internal object InboxReview {
    private val platforms = mapOf("com.whatsapp" to "WhatsApp", "com.facebook.orca" to "Messenger",
        "com.facebook.mlite" to "Messenger Lite")
    private data class Ref(val pkg:String,val key:String,val posted:Long,val title:String)
    private data class Review(val refs:List<Ref>,val expires:Long,val source:String,var index:Int,
                              var draft:String? = null)
    private var review: Review? = null
    @Synchronized fun clear() { review = null }
    private val wa = Regex("""(?i)whats?\s*app|व्हाट्सऐप|व्हाट्सएप|वाट्सऐप""")
    private val messenger = Regex("""(?i)\b(?:facebook )?messenger(?: lite)?\b|मैसेंजर|मेसेंजर""")
    private val read = Regex("""(?i)\b(?:unread|new|check|read|analyse|analyze|explain|summari[sz]e|padho|batao|dikhao|dekho|aaya|bheja)\b|नए|नये|पढ़|बताओ|देखो|भेजा|आया""")
    private val messages = Regex("""(?i)\b(?:unread|messages?|msgs?|chats?|inbox|notifications?)\b|मैसेज|मेसेज|संदेश""")
    private val mutating = Regex("""(?i)\b(?:send|reply|write|forward|delete|business|type|don't|never|mat|not)\b|भेज दो|लिख|मत |नहीं""")
    private val names = listOf(
        Regex("""(?i)^what (?:message|msg) did (.+?) (?:send|write)(?: me)?$"""),
        Regex("""(?i)^(.+?) (?:का|ka) (?:क्या|kya) (?:मैसेज|message|संदेश) (?:आया|aaya)(?: है| hai)?$"""),
        Regex("""(?i)^(?:please )?(?:read|check|explain|show(?: me)?|summari[sz]e) (?:all |the |my |new |latest |unread )*(?:messages?|msgs?|chats?) (?:from|by) (.+)$"""),
        Regex("""(?i)^(?:please )?(?:read|check|show(?: me)?|explain) (.+?)(?:’s|'s) (?:new |latest |unread )*(?:messages?|chats?)$"""),
        Regex("""(?i)^what (?:did|has) (.+?) (?:say|send|write|sent|said)(?: to me| me)?$"""),
        Regex("""(?i)^(.+?) (?:ne|ने) (?:kya|क्या) (?:(?:message|msg|मैसेज|संदेश) )?(?:bheja|likha|kaha|भेजा|लिखा|कहा)(?: hai| है)?$"""),
        Regex("""(?i)^(.+?) (?:ka|ke|के|का) (?:new |naye |नए )?(?:messages?|msgs?|मैसेज|संदेश)(?: ko)? (?:padho|batao|dikhao|dekho|पढ़ो|बताओ|देखो|पढ़ कर सुनाओ)$""")
    )
    internal fun sender(q:String):String? {
        val stripped=q.trim().trimEnd('?','!','.','।').replace(wa,"").replace(messenger,"")
            .replace(Regex("""(?i)^(?:on |in |pe |par |पर )+| (?:on|in|pe|par|पर) *$"""),"").trim()
            .replace(Regex("""(?i)^(?:pe|par|पर) +"""),"").replace(Regex("""\s+""")," ")
        return names.firstNotNullOfOrNull { it.matchEntire(stripped)?.groupValues?.get(1)?.trim() }
            ?.takeIf { it.length in 1..90 }
    }
    fun requested(q:String) = (!mutating.containsMatchIn(q) ||
        (q.startsWith("what ",true) && sender(q)!=null && q.contains(" send",true))) &&
        ((wa.containsMatchIn(q) || messenger.containsMatchIn(q)) && read.containsMatchIn(q) && messages.containsMatchIn(q) ||
            (sender(q)!=null && (messages.containsMatchIn(q) || wa.containsMatchIn(q) || messenger.containsMatchIn(q))))
    private val response = Regex("""(?i)^(?:please )?(?:reply (?:to )?(?:him|her|them|this chat)|(?:usko|use|isko) reply(?: karo| kar do)?|(?:उसे|उसको|इसको) (?:रिप्लाई|जवाब)(?: करो| कर दो| दो)?)(?:[,: ]+(?:(?:saying|with|that|ki|कि) )?(.+))?$""")
    fun replyBody(q:String) = response.matchEntire(q.trim())?.groupValues?.get(1)?.trim()?.trim('"','“','”').orEmpty()
    private val suggestion = Regex("""(?i)(?:suggest (?:a |an )?(?:reply|response)|(?:how|what) (?:should|can|could) i (?:reply|respond|say)(?: to (?:him|her|them))?|(?:main |mai )?(?:kya reply (?:du|dun|doon|karu|karun|de sakta hu|de sakta hoon)|reply kya (?:du|dun|karu|karun))|(?:मैं )?(?:क्या (?:रिप्लाई|जवाब) (?:दूँ|दूं|करूँ|करूं|दे सकता हूं|दे सकता हूँ)|(?:जवाब|रिप्लाई) क्या (?:दूँ|दूं|करूँ|करूं)))""")
    internal fun wantsSuggestion(q:String) = suggestion.matches(q.trim().trimEnd('?','!','.','।'))
    internal fun draftFor(text:String,hindi:Boolean):String? {
        if(text.isBlank() || secret.containsMatchIn(text)) return null
        val low=text.lowercase()
        return when {
            Regex("""\b(?:thank you|thanks|thx)\b|धन्यवाद|शुक्रिया""").containsMatchIn(low) -> if(hindi) "कोई बात नहीं!" else "You’re welcome!"
            Regex("""\b(?:how are you|kaise ho|kya haal)\b|कैसे हो|कैसे हैं""").containsMatchIn(low) -> if(hindi) "पूछने के लिए शुक्रिया! तुम कैसे हो?" else "Thanks for asking! How are you?"
            Regex("""\b(?:meet|meeting|call|free today|available|milna)\b|मिलना|कॉल""").containsMatchIn(low) -> if(hindi) "तुम्हें कौन सा समय ठीक लगेगा?" else "What time would work for you?"
            Regex("""^(?:hey|hi|hello|नमस्ते|हेलो)[!. ]*$""").matches(low) -> if(hindi) "नमस्ते! कैसे हो?" else "Hey! How’s it going?"
            else -> if(hindi) "मैसेज मिला। मैं देख कर बताता हूँ।" else "Thanks for the message. Let me check and get back to you."
        }
    }
    private val screen = Regex("""(?i)^(?:please )?(?:watch|read|explain|analyse|analyze|describe|scan|check|look at) (?:my |the |this |current )?screen(?: (?:and |then )?(?:give (?:me )?a plan|explain(?: it)?|tell me what to do next))?[?.!]*$|^(?:screen (?:dekho|samjhao)|स्क्रीन (?:देखो|समझाओ))$""")
    private val secret = Regex("""(?i)\b(?:otp|password|passcode|verification code|pin|cvv)\b|पासवर्ड|ओटीपी""")
    fun explain(text:String):String {
        if (secret.containsMatchIn(text)) return "Sensitive message hidden."
        val detail = when {
            text.contains('?') || text.contains('？') -> "They’re asking a question"
            Regex("""(?i)\b(?:please|can you|could you|pls|kar do)\b|कृपया""").containsMatchIn(text) -> "Possible request"
            else -> "Message"
        }
        return "$detail — " + text.take(400) + if (text.length>400) " … preview shortened" else ""
    }

    @Synchronized fun handle(c:Context,q:String,source:String,current:()->Boolean):String? {
        val now = android.os.SystemClock.elapsedRealtime()
        val state = review?.takeIf { it.expires > now && it.source == source }
        val command=q.trim().trimEnd('.','?','!','।')
        val named=sender(q)
        val start = requested(q) || (state!=null && named!=null && !mutating.containsMatchIn(q))
        val reply = response.matches(command) || response.matches(q)
        val suggest = wantsSuggestion(q) || (reply && wantsSuggestion(replyBody(q)))
        val accept = command.lowercase() in setOf("send that reply","send suggested reply","send this suggestion","वही जवाब भेज दो","wahi reply bhej do")
        val repeat = command.lowercase() in setOf("what did he say","what did she say","read that again","क्या मैसेज उसने दिया","उसने क्या कहा","उसने क्या मैसेज भेजा","usne kya kaha","usne kya message bheja")
        val next = command.lowercase() in setOf("next","next chat","next message","अगला","अगला मैसेज","agla","agla message")
        val number = Regex("""(?i)^(?:read |open )?(?:chat|message|चैट|मैसेज) (\d+)$""").matchEntire(command)?.groupValues?.get(1)?.toIntOrNull()
        val inspect = screen.matches(q)
        if (!start && !reply && !inspect && !suggest && !accept && !(state!=null && (next || repeat || number!=null))) {
            review=null
            return null
        }
        if ((start && !repeat) || inspect) review=null
        if (!current()) return null
        if (c.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true || JarvisPolicy.sleeping) {
            clear()
            return "Unlock your phone and ask again."
        }
        if (inspect) {
            val fg = SkydiveAccessibilityService.foregroundPackage()
            if (fg.isBlank() || JarvisPolicy.protected(c,fg)) return "This screen is unavailable or private."
            val snap = LiveScreenMemoryEngine.refreshNow(c,false)?.takeIf { it.packageName==fg && current() }
                ?: return "Screen changed or inaccessible. Check Accessibility and try again."
            val labels = (snap.headerLabels+snap.contentSnippets).distinct().filterNot(secret::containsMatchIn).take(7)
            val actions = snap.buttons.filter { it.clickable && it.label.isNotBlank() && !secret.containsMatchIn(it.label) }
                .map { it.label.take(45) }.distinct().take(4)
            val plan = when {
                fg in platforms && snap.buttons.any { it.editable } -> "Check the chat name, read the latest message, then dictate your reply."
                fg in platforms -> "Ask me to read new ${platforms[fg]} messages, then choose a chat number."
                actions.isEmpty() -> "I can’t identify a reliable tap target. Tell me what you want to find."
                else -> "Choose a visible control — " + actions.joinToString(", ") + ". Say click and its name."
            }
            return "${snap.appName} · ${snap.screenKind}. " + labels.joinToString(". ").ifBlank { "No readable labels." } + "\nNext — $plan"
        }
        // If an alert was cleared, only read a currently visible chat whose header matches.
        // Never infer authorship from bubble position or turn this fallback into a send target.
        fun visibleChat():String? {
            if (!start || repeat || named==null || !current() ||
                !AutomationSettings.isEnabled(c,AutomationFeature.SCREEN_CONTROL)) return null
            val fg=SkydiveAccessibilityService.foregroundPackage()
            if (fg !in platforms || JarvisPolicy.protected(c,fg) ||
                (wa.containsMatchIn(q) && fg!="com.whatsapp") ||
                (messenger.containsMatchIn(q) && fg=="com.whatsapp")) return null
            val svc=SkydiveAccessibilityService.instance ?: return null
            val tree=runCatching { svc.captureUiTree(140,fullLabels=true) }.getOrNull() ?: return null
            if(tree.foregroundPackage!=fg || !current() || SkydiveAccessibilityService.foregroundPackage()!=fg) return null
            val texts=ai.skydive.agent.automation.ScreenCommands.visibleChatMessages(tree,named)
            if(texts.isEmpty()) return null
            return "Visible messages in $named on ${platforms[fg]}. These may include your own replies.\n" +
                texts.joinToString("\n",transform=::explain)
        }
        if (!AutomationSettings.isEnabled(c,AutomationFeature.NOTIFICATION_REPLIES)) {
            clear()
            return visibleChat() ?: "Enable Notification Reading & Replies in Automation Studio."
        }
        val svc = SkydiveNotificationService.instance ?: return visibleChat() ?: "Enable Notification Access for JARVIS AI first."
        val refresh=start && !repeat
        val targets = when {
            !refresh -> state?.refs?.map { it.pkg }?.toSet() ?: return "Ask me to read WhatsApp or Messenger messages first."
            wa.containsMatchIn(q) && !messenger.containsMatchIn(q) -> setOf("com.whatsapp")
            messenger.containsMatchIn(q) && !wa.containsMatchIn(q) -> setOf("com.facebook.orca","com.facebook.mlite")
            else -> platforms.keys
        }.filterNot { JarvisPolicy.protected(c,it) }
        if(targets.isEmpty()) { clear(); return "This app is private." }
        val live = runCatching { svc.activeNotifications.orEmpty().filter {
            it.packageName in targets && !it.isOngoing && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
            it.notification.category != Notification.CATEGORY_CALL
        }.sortedByDescending { it.postTime } }.getOrNull() ?: return "Message previews are unavailable."
        fun title(n:Notification) = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        fun notification(ref:Ref) = live.filter { it.packageName==ref.pkg && it.key==ref.key &&
            title(it.notification)==ref.title }.maxByOrNull { it.postTime }?.notification
        fun parts(n:Notification?) = n?.extras?.getParcelableArray(Notification.EXTRA_MESSAGES)?.mapNotNull {
            val b = it as? android.os.Bundle ?: return@mapNotNull null
            val txt = b.getCharSequence("text")?.toString()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val who = b.getCharSequence("sender")?.toString()?.trim().orEmpty()
            if (who.isNotBlank() && !who.equals(n?.let(::title), ignoreCase = true)) "$who: $txt" else txt
        }.orEmpty().ifEmpty { listOfNotNull((n?.extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: n?.extras?.getCharSequence(Notification.EXTRA_TEXT))?.toString()) }
        val session = if (refresh) {
            val refs = live.map { Ref(it.packageName,it.key,it.postTime,title(it.notification)) }
                .filter { it.title.isNotBlank() && (named==null || it.title.equals(named,true)) }
            if (Regex("""(?i)\b(?:open|go to|go in|kholo)\b|खोल""").containsMatchIn(q) && current()) {
                runCatching { targets.firstNotNullOfOrNull { c.packageManager.getLaunchIntentForPackage(it) }?.let {
                    c.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                } }
            }
            if (refs.isEmpty()) return visibleChat() ?: if(named!=null) "No active preview matches $named exactly. Check the chat name or open the conversation."
                else "No active message previews. Muted and cleared chats may still have unread messages."
            Review(refs,now+120000,source,if(refs.size==1) 0 else -1).also { review=it }
        } else state ?: return "Ask me to read new messages first."
        if(next || number!=null) {
            val index = number?.minus(1) ?: (session.index+1)
            session.draft=null
            if (index !in session.refs.indices) {
                session.index=-1
                return "No such chat. Choose 1 to ${session.refs.size}."
            }
            session.index=index
        }
        if (reply || suggest || accept || repeat) {
            val ref = session.refs.getOrNull(session.index) ?: return "Choose a chat number first."
            val alert = notification(ref) ?: run { clear(); return "The chat changed. Read the inbox again before replying." }
            if(suggest) {
                val draft=draftFor(parts(alert).lastOrNull().orEmpty(),q.any { it in 'ऀ'..'ॿ' } || q.contains("kya",true))
                session.draft=draft
                return if(draft==null) "I can’t suggest a reply for a hidden or sensitive message."
                    else "Suggested reply to ${ref.title} on ${platforms[ref.pkg]} — “$draft” Say “send that reply” to send it."
            }
            if(reply || accept) {
                val body=if(accept) session.draft ?: return "Ask me to suggest a reply first." else replyBody(q)
                if (body.none(Char::isLetterOrDigit) || body.lowercase().trimEnd('?','!','.') in setOf("now","please","karo","करो","what should i say","ki","कि","saying","with"))
                    return "What should I say to ${ref.title}? Say reply him followed by your message."
                if(!current() || JarvisPolicy.asleep(c)) return "Cancelled."
                review=null
                return SkydiveNotificationService.replyToNotification(ref.pkg,ref.title,body,ref.key,ref.posted,current).detail
            }
        }
        val selected = if(refresh) session.refs.indices.take(5) else listOf(session.index)
        val lines = selected.map { i ->
            val ref=session.refs[i]
            val body=parts(notification(ref)).joinToString("\n",transform=::explain).ifBlank { "Preview unavailable or changed. Refresh the inbox." }
            "${i+1}. ${ref.title} · ${platforms[ref.pkg]} — $body"
        }
        val tip=if(session.index<0) "Say chat 1 to select, or next to review one by one." else "Say suggest a reply, reply him followed by your message, or next."
        return "${session.refs.size} active ${if(session.refs.size==1) "alert" else "alerts"}. $tip\n" + lines.joinToString("\n").let { if(it.length>3600) it.take(3600)+" … Open a chat for more." else it }
    }
}
