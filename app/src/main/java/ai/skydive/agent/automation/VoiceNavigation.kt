package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.core.JarvisPolicy
import android.content.Intent
import kotlinx.coroutines.delay

internal object VoiceNavigation {
    private val launch = Regex("""^(?:please )?(?:open |launch |go to |go in |go into )?(instagram|इंस्टाग्राम|telegram|टेलीग्राम|टेलिग्राम) (?:में जाकर|में जाओ और|पर जाकर|me jaake|mein jaakar|open करो और|open karo aur|खोलो और|open करके|open karke|ओपन करके|खोलकर|खोल के|खोलकर फिर|खोल के फिर|and then|and|और) (.+)$""")
    private val row = Regex("""^(?:(?:open|tap|click|क्लिक)(?: on)? (?:the )?)?(?:जो )?(.+?) (?:का )?(?:channel|chat|चैनल|चैट)(?: है)?(?: (?:उस पर|उस पे|उसमें|पर|पे|को|ko|pe|par))?(?: (?:खोलो|खोल|kholo|khol|open|ओपन|क्लिक|click|tap)(?: करो| कर दो| दो| karo| kar do)?)?$""")
    private val prohibited = Regex("""(?:^| )(?:मत|नहीं|नही|not|never|don't|don't ever|mat|nahi|cancel|stop)(?: |$)""")
    private val cursorWords = setOf("click","tap","click here","tap here","click at cursor","click the cursor","yahan par click karo","yaha pe click karo","yahan pe click karo","यहाँ पे क्लिक करो","यहां पे क्लिक करो","यहाँ क्लिक करो","यहां क्लिक करो","यहाँ click करो","यहां click करो","यहाँ पर क्लिक करो","यहां पर क्लिक करो","yahan click karo")
    fun cursorCommand(s:String) = s in cursorWords
    fun parse(s:String,pkg:String): ScreenVoice.Command? {
        if (prohibited.containsMatchIn(s)) return null
        val order=s.replaceFirst(Regex("""^(?:telegram|टेलीग्राम|टेलिग्राम) (?:में|पर|mein|me|pe) (?!जाकर|जाओ|jaake|jaakar)"""),"telegram and ")
        val app = launch.matchEntire(order.replace(", ", " ").replace("ओपन कर के ","ओपन करके ").replace("open कर के ","open करके "))
        if (app != null) {
            val ig = app.groupValues[1] in setOf("instagram","इंस्टाग्राम")
            val next = app.groupValues[2].removePrefix("फिर ").removePrefix("उसमें ")
            if (launch.matches(next)) return null
            val command = ScreenVoice.parse(next, if (ig) "com.instagram.android" else "org.telegram.messenger")
            if (command is ScreenVoice.Instagram || command is ScreenVoice.Tap || command is ScreenVoice.Scroll || command == ScreenVoice.Channels || command == ScreenVoice.Previous)
                return ScreenVoice.Launch(ig,command,ig && command is ScreenVoice.Tap && channelOrder(next))
            return null
        }
        if (s in setOf("click on the marked point","click the marked point")) return ScreenVoice.MarkedPoint
        if (cursorCommand(s)) return ScreenVoice.Point
        if (s in setOf("उसमें click करो","उसमें क्लिक करो","उस पर क्लिक करो","उस पर click करो","click that one")) return ScreenVoice.Previous
        if (Regex("""(?:scroll|स्क्रॉल|स्क्रोल)(?: down| नीचे)?(?: करो| कर दो| karo| kar do)?""").matches(s)) return ScreenVoice.Scroll("down")
        if (s in setOf("scroll up","scroll up करो","scroll up karo","ऊपर स्क्रॉल करो")) return ScreenVoice.Scroll("up")
        if (s in setOf("screen देखो","स्क्रीन देखो","screen dekho")) return ScreenVoice.Inspect
        if (ScreenCommands.isMessagingPackage(pkg)) {
            if(s in setOf("open this channel","open that channel","open this chat","open that chat","इस चैनल को खोलो","उस चैनल को खोलो","ye channel kholo","is channel ko open karo")) return ScreenVoice.Previous
            if (Regex("""(?:(?:screen|स्क्रीन) देखो,? )?(?:and |और )?(?:यहां पर |यहाँ पर )?(?:कौन से-कौन से चैनल दिख रहे हैं|कौन से चैनल दिख रहे हैं|कौन से-कौन से channel दिख रहे हैं|which channels are visible|show visible channels|list visible chats)""").matches(s)) return ScreenVoice.Channels
            val normalized = s.replace(", "," ").replace(Regex("""^(?:इस |उस )?(?:chat|चैट|channel|चैनल) (?:पर |पे |को )?(?:click|क्लिक|tap) (?:करो|कर दो|karo) (.+)$"""), "click $1 chat")
            val named=Regex("""^(?:open|click on|tap|select) (?:the )?(?:channel|chat) (?:named |called )?(.+)$""").matchEntire(normalized)
            val name = named?.groupValues?.get(1) ?: row.matchEntire(normalized)?.groupValues?.get(1)?.removeSuffix(" वाली")?.removeSuffix(" वाला")?.removeSuffix(" की")?.removeSuffix(" ka")
            if (name != null && name.length in 1..64 && Regex("""(?:^| )(?:click|tap|select|क्लिक|open|ओपन|खोलो|खोल|kholo|khol)(?: |$)""").containsMatchIn(s) &&
                !Regex("""(?:^| )(?:and|then|और|फिर|send|delete|forward|share)(?: |$)""").containsMatchIn(name)) return ScreenVoice.Tap(name)
        }
        return null
    }

    fun requestsRow(s:String)=Regex("""(?i)(?:^|[ ,])(?:channel|chat|चैनल|चैट)(?:[ ,.!?।]|$)""").containsMatchIn(s)
    fun telegram(pkg:String)=pkg=="org.telegram.messenger" || pkg=="org.telegram.messenger.web"
    private fun key(s:String)=ScreenCommands.stripEmojisAndDecorations(s).trim().lowercase().removePrefix("@")
    fun namedRows(t:UiTreeSnapshot,name:String)=rows(t).filter {
        val title=primary(it.label)
        title.equals(name,true) || (key(name).isNotBlank() && key(title)==key(name))
    }
    fun opened(t:UiTreeSnapshot,name:String)=t.nodes.any {
        !it.password && !it.editable && !it.scrollable && it.centerY<t.screenHeight*.15f &&
            it.bottomPx-it.topPx<t.screenHeight*.11f && it !in rows(t) &&
            key(name).isNotBlank() && key(primary(it.label))==key(name)
    }

    fun channelOrder(s:String) = row.matches(s)
    private fun title(label:String) = label.substringBefore('\n').substringBefore(',').trim()
    // Navigation can open shared channels. Message recipient checks stay separate.
    fun rows(t:UiTreeSnapshot) = t.nodes.filter { n ->
        n.clickable && !n.scrollable && !n.editable && !n.password &&
            n.rightPx-n.leftPx >= t.screenWidth*.55 && n.topPx >= t.screenHeight*.06 &&
            n.bottomPx <= t.screenHeight*.96 && n.bottomPx-n.topPx in 1..(t.screenHeight*.23).toInt() &&
            n.label.isNotBlank() && !Regex("snippet|preview|message_text|avatar").containsMatchIn(n.viewIdResourceName)
    }
    fun primary(label:String):String {
        val first = title(label).removePrefix("Channel: ").removePrefix("Group: ").removePrefix("चैनल: ")
        return if (first.lowercase() in setOf("channel","group","चैनल") && ',' in label)
            title(label.substringAfter(',')) else first
    }
    private data class Reference(val pkg:String,val epoch:Long,val label:String,val time:Long)
    @Volatile private var last:Reference? = null
    fun list(t:UiTreeSnapshot):String {
        val names = rows(t).sortedBy { it.topPx }.map { primary(it.label) }.filter { it.isNotBlank() }
        last = names.singleOrNull()?.let { Reference(t.foregroundPackage,t.epochId,it,android.os.SystemClock.elapsedRealtime()) }
        return if (names.isEmpty()) "No readable chat names yet." else "Visible rows include " + names.take(8).joinToString { it.take(48) }
    }
    fun previous(pkg:String) = last?.takeIf { it.pkg==pkg && it.epoch==Screen.currentEpoch() &&
        android.os.SystemClock.elapsedRealtime()-it.time in 0..15000L }?.label

    suspend fun open(svc:Screen,cmd:ScreenVoice.Launch,origin:String,active:()->Boolean):String? {
        val packages = if(cmd.instagram) listOf("com.instagram.android","com.instagram.lite")
            else listOf("org.telegram.messenger","org.telegram.messenger.web")
        if(origin in packages) return origin
        val (pkg,intent) = packages.firstNotNullOfOrNull { p -> svc.packageManager.getLaunchIntentForPackage(p)?.let { p to it } } ?: return null
        if(!active() || JarvisPolicy.protected(svc,pkg) || Screen.foregroundPackage()!=origin) return null
        Screen.markExpectedTransition(pkg,3500L)
        svc.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        repeat(45) {
            delay(65)
            if(!active()) return null
            val fg = Screen.foregroundPackage()
            if(fg == pkg) {
                val t = runCatching { svc.captureUiTree(220,updateActionCache=false) }.getOrNull() ?: return@repeat
                if(!cmd.instagram && cmd.next is ScreenVoice.Tap && t.foregroundPackage==pkg) {
                    if(ScreenVoice.matches(t,cmd.next.label).isNotEmpty() || it>=15) return pkg
                    return@repeat
                }
                if(t.foregroundPackage==pkg && t.nodes.any { n -> n.clickable } &&
                    (cmd.next !is ScreenVoice.Instagram || InstagramVoice.tab(t,cmd.next.action)!=null || svc.viewerVisible(t) || InstagramVoice.isProfile(t))) return pkg
            } else if(fg.isNotBlank() && fg!=origin && !fg.contains("launcher")) return null
        }
        return null
    }
}
