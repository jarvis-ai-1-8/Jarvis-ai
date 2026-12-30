package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.core.*
import ai.skydive.agent.overlay.ScreenMarker
import ai.skydive.agent.service.McpState
import ai.skydive.agent.voice.StandaloneTools
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

internal object ScreenVoice {
    sealed interface Command
    data class Instagram(val action: InstagramVoice.Action): Command
    data class Prompt(val request: PromptHandoff.Request): Command
    data class Document(val name:String,val category:Boolean,val book:Boolean=false,val reference:String="",val folder:Boolean=false):Command
    data class Tap(val label: String): Command
    data class Type(val content: String): Command
    data class Launch(val instagram:Boolean,val next:Command,val inbox:Boolean=false):Command
    data class Scroll(val direction:String):Command
    data class Back(val target:BackNavigation.Target):Command
    data class Numbers(val number:Int?):Command
    data class Location(val x:Int,val y:Int):Command
    private val position = Regex("""(?:click|tap)(?: at)? (\d{1,3})(?:%| percent)?[, ]+?(\d{1,3})(?:%| percent)?""")
    data class PhoneEnding(val digits:String):Command
    object OpenWhatsApp:Command
    object MarkedPoint:Command
    object Point:Command
    object Previous:Command
    object Channels:Command
    object Mark: Command
    object Inspect: Command
    object Paste: Command
    object Unclear: Command
    private val type = Regex("""(?is)^(?:please )?(?:type karo|type kar do|type|टाइप करो|टाइप कर दो)[: ]+(.+)$""")
    private val click = Regex("""^(?:please |प्लीज |प्लीज़ )?(?:click|tap|press|select|क्लिक|टैप)(?: on)? (?:the )?(.+)$""")
    private val reverse = Regex("""^(.+?) (?:pe |par |पर |पे |को |ko )?(?:karke |करके )?(?:click|tap|press|क्लिक|टैप)(?: karo| kar do| कर दो| करो| करदो)?$""")
    private val role = Regex(""" (?:button|option|tab|icon|menu item|channel|chat|group|बटन|ऑप्शन|विकल्प|टैब|आइकन|आइकॉन|चैनल|चैट|ग्रुप)$""")
    // Explicit UI roles distinguish "open Library tab" from an app launch.
    private val openControl = Regex("""^(?:please |प्लीज़ |प्लीज )?(?:open|go to|choose|ओपन|खोलो)(?: the)? (.+)$""")
    private val controlSuffix = Regex("""^(.+?) (?:pe |par |पर |पे |को |ko )?(?:open|ओपन|खोलो|खोल|kholo|khol|दबाओ|select|सेलेक्ट|click|क्लिक|tap|टैप|press)(?: करो| कर दो| करदो| दो| karo| kar do| kardo| do)?$""")
    private val linkWord = Regex(""" (?:का|वाला|वाली|वाले|का जो|पर|पे|ka|wala|wali|wale|pe|par)$""")
    private fun explicitControl(text:String):String? {
        if(compound.containsMatchIn(text)) return null
        val phrase = openControl.matchEntire(text)?.groupValues?.get(1)
            ?: click.matchEntire(text)?.groupValues?.get(1)
            ?: controlSuffix.matchEntire(text)?.groupValues?.get(1) ?: return null
        if(!role.containsMatchIn(phrase)) return null
        return phrase.replace(role,"").replace(linkWord,"").trim().takeIf { it.isNotEmpty() }
    }
    private val compound = Regex("""(?:^| )(?:then|and|aur|फिर|और|मत|नहीं|don't|never|not|nahi|mat)(?: |$)""")
    private val aliases = listOf(setOf("0","zero","ज़ीरो","जीरो","शून्य","०"),
        setOf("reel","reels","रील","रील्स"),setOf("settings","setting","सेटिंग","सेटिंग्स"),setOf("about","अबाउट"),
        setOf("profile","प्रोफ़ाइल","प्रोफाइल","my profile","your profile"),setOf("messages","मैसेज","मेसेज","संदेश"),setOf("paste","पेस्ट"),setOf("search","सर्च","खोजें"))
    private val myChats = Regex("""(?:mere|meri|mera|my|मेरे|मेरी|मेरा) (?:chats?|चैट(?:्स)?)""")
    private val chatTabs = setOf("chats","chat","चैट","चैट्स","my chats","my chat")
    fun parse(raw:String, pkg:String): Command? {
        val input = ai.skydive.agent.voice.JarvisPlan.command(raw).trim()
        if (input.isEmpty()) return null
        if (ScreenMarker.question(input)) return Mark
        PromptHandoff.parse(input,pkg)?.let { return Prompt(it) }
        val s = ScreenCommands.clean(input).lowercase().trimEnd('?', '.', '!', '।').trim().replace(Regex("""\s+""")," ")
        if (s in setOf("what's on my screen","what is on my screen","read my screen","what do you see on my screen","स्क्रीन पर क्या है","स्क्रीन पे क्या है")) return Inspect
        if (s in setOf("whatsapp pe click karo","whatsapp par click karo","click whatsapp","व्हाट्सएप पर क्लिक करो","व्हाट्सऐप पे क्लिक करो")) return OpenWhatsApp
        VoiceNumbers.parse(s)?.let { return it }
        WhatsAppSuffix.parse(s,pkg)?.let { return PhoneEnding(it) }
        when (s) {
            "click center","click centre","tap center","click in the middle","beech mein click karo","बीच में क्लिक करो" -> return Location(50,50)
        }
        position.matchEntire(s)?.let {
            val x = it.groupValues[1].toInt()
            val y = it.groupValues[2].toInt()
            return if (x in 0..100 && y in 0..100) Location(x,y) else null
        }
        BackNavigation.parse(s)?.let { return Back(it) }
        val spokenTarget = reverse.matchEntire(s)?.groupValues?.get(1) ?: click.matchEntire(s)?.groupValues?.get(1)
        if (spokenTarget != null && myChats.matches(spokenTarget)) return Tap("chats")
        val control=explicitControl(s)
        DocumentVoice.parse(s,pkg)?.let { if(control==null || it.category || it.folder) return it }
        VoiceNavigation.parse(s,pkg)?.let { return it }
        VisibleVoiceTap.spokenName(s)?.let { if (!InstagramVoice.instagram(pkg) || InstagramVoice.parse(input,pkg)==null) return Tap(it) }
        InstagramVoice.parse(input,pkg)?.let { return Instagram(it) }
        if (s in setOf("paste","paste here","paste it","paste karo","paste kar do","yahan paste karo","पेस्ट करो","पेस्ट कर दो","यहाँ पेस्ट करो","यहां पेस्ट करो")) return Paste
        type.matchEntire(input)?.let {
            val payload = it.groupValues[1].trim()
            if (payload.isEmpty() || payload.length > 4000 || Regex("""(?i)\b(?:and then|then send|and send|and submit)\b|और भेज""").containsMatchIn(payload)) return null
            return Type(payload)
        }
        if(control!=null && InstagramVoice.instagram(pkg)) {
            InstagramVoice.parse("click $control",pkg)?.let { return Instagram(it) }
        }
        val query = control ?: click.matchEntire(s)?.groupValues?.get(1) ?: reverse.matchEntire(s)?.groupValues?.get(1)
            ?: if (s in setOf("open settings","open setting","open about","open the settings","open the about")) s.substringAfterLast(' ') else return null
        if (compound.containsMatchIn(s)) return null
        val label = query.replace(Regex("""^(?:(?:नीचे |at the )?(?:bottom|बॉटम|नीचे)(?: में| पर)? |(?:जो )?)(?:जो )?"""),"")
            .replace(Regex("""(?: का)? (?:option|ऑप्शन)? ?(?:दिख रहा है|है),? (?:उस|उसमें)$"""),"").replace(role,"").removeSuffix(" पे").removeSuffix(" पर").removeSuffix(" pe").removeSuffix(" par").trim()
        if (InstagramVoice.instagram(pkg) && Regex("""\breels?\b|\breals?\b|रील|रिल|रियल""").containsMatchIn(label)) return Unclear
        if (label.length !in 1..70 || label in setOf("it","this","here","there","back","home","on","this one","that","करो","कर दो","भेजें","सेंड","पठाउनुहोस्") || ScreenCommands.isSend(label)) return null
        return Tap(label)
    }

    fun matches(tree:UiTreeSnapshot, label:String): List<ai.skydive.agent.accessibility.UiNodeSnapshot> {
        val norm = label.trim().lowercase()
        if (norm == "chats") return chatTabs.flatMap { TapTarget.named(tree.nodes,it) }.distinct()
        val direct = (aliases.firstOrNull { norm in it } ?: setOf(norm))
            .flatMap { TapTarget.named(tree.nodes,it) }.distinct()
        val rows = if (ScreenCommands.isMessagingPackage(tree.foregroundPackage)) VoiceNavigation.rows(tree) else emptyList()
        val exact = (direct + rows.filter { VoiceNavigation.primary(it.label).equals(norm,true) }).distinct()
        if (exact.isNotEmpty() || norm.length < 3 || ScreenCommands.isChatControl(norm) || ScreenCommands.isSend(norm)) return exact
        // Match only a whole word or a close cross-script rendering of the row title.
        // A message preview or an arbitrary substring must never identify a chat.
        return rows.filter { row ->
            val title = VoiceNavigation.primary(row.label).lowercase()
            title.startsWith("$norm ") || title.endsWith(" $norm") ||
                (norm.any { it in 'ऀ'..'ॿ' } != title.any { it in 'ऀ'..'ॿ' } &&
                    ai.skydive.agent.capabilities.CrossScriptMatcher.scoreCrossScriptMatch(norm,title)>=.90f)
        }
    }

    suspend fun run(cmd:Command,pkg:String,backend:PhoneAgentBackend?,namedRow:Boolean=false,active:()->Boolean):String {
        if (!active()) return "Stopped."
        if (cmd == Mark) return ScreenMarker.answer()
        if (cmd is Prompt) return PromptHandoff.run(cmd.request,active)
        val svc = Screen.instance ?: return "Enable Screen Control in Android Accessibility."
        if (cmd is Instagram) return InstagramVoice.run(cmd.action,pkg,active)
        if (cmd == Unclear) return "I couldn't verify the Reels tab. No tap was made."
        fun valid() = active() && !StandaloneTools.blocked() && !JarvisPolicy.asleep(svc) &&
            !JarvisPolicy.protected(svc,pkg) && AutomationSettings.isEnabled(svc,AutomationFeature.SCREEN_CONTROL) &&
            !svc.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked &&
            svc.getSystemService(android.os.PowerManager::class.java).isInteractive && Screen.foregroundPackage()==pkg
        if (!valid()) return "Screen Control is paused or this screen is unavailable."
        if (cmd == Inspect) return svc.quickScreenSummary()
        if (cmd is PhoneEnding) return WhatsAppSuffix.open(svc,pkg,cmd.digits,::valid)
        if (cmd is Location) {
            val window = svc.cursorWindow() ?: return "No active app window."
            val (w,h) = Screen.screenSize(svc)
            return svc.tapPointVerified(w*cmd.x/100f,h*cmd.y/100f,cursorGuard={
                valid() && svc.cursorWindow()==window && Screen.screenSize(svc)==(w to h)
            }).detail
        }
        if (cmd == OpenWhatsApp && McpState.mode.value == AgentMode.ACT) {
            val dest = "com.whatsapp"
            val launch = svc.packageManager.getLaunchIntentForPackage(dest) ?: return "WhatsApp is unavailable."
            if (!valid() || JarvisPolicy.protected(svc,dest)) return "Stopped."
            Screen.markExpectedTransition(dest,3000L)
            svc.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            return if (svc.awaitPackageReadyBlocking(dest,maxWaitMs=1600L)) "WhatsApp opened." else "WhatsApp launch requested."
        }
        if (cmd == Point || cmd == MarkedPoint) {
            if (McpState.mode.value != AgentMode.ACT) return "Switch to Act mode to control the screen."
            return if (cmd == MarkedPoint) ScreenMarker.tap(pkg,::valid) else ScreenMarker.tapHere(pkg,::valid)
        }
        if (cmd is Tap && McpState.mode.value == AgentMode.ACT) {
            val isRowLike = namedRow || ScreenCommands.isMessagingPackage(pkg) || VisibleVoiceTap.hasRowRole(cmd.label)
            VisibleVoiceTap.tryTap(svc,pkg,cmd.label,isRowLike,::valid)?.let { return it }
        }
        if (backend == null) return "Phone control is disconnected. Reconnect Jarvis."
        if (McpState.mode.value != AgentMode.ACT) return "Switch to Act mode to control the screen."
        if (cmd is Numbers) return VoiceNumbers.run(cmd,backend,::valid)
        if(cmd is Back) return BackNavigation.perform(svc,cmd.target,pkg,active).detail
        if (cmd is Document) return DocumentVoice.run(svc,pkg,cmd,::valid)
        if (cmd is Launch) {
            val dest = VoiceNavigation.open(svc,cmd,pkg,active) ?: return "The app hasn't opened yet."
            if (cmd.inbox && cmd.next is Tap && active() && Screen.foregroundPackage()==dest) {
                val view = svc.captureUiTree(220,updateActionCache=false)
                if (view.foregroundPackage!=dest) return "Stopped."
                if (matches(view,cmd.next.label).isEmpty() && InstagramVoice.tab(view,InstagramVoice.Action.MESSAGES)!=null) {
                    InstagramVoice.run(InstagramVoice.Action.MESSAGES,dest,active)
                    if (!active() || Screen.foregroundPackage()!=dest) return "Stopped."
                }
            }
            return run(cmd.next,dest,backend,namedRow,active)
        }
        if (cmd == Previous) {
            val name = VoiceNavigation.previous(pkg) ?: return if(namedRow) "Which channel name should I open?" else ScreenMarker.tap(pkg,::valid)
            return run(Tap(name),pkg,backend,true,active)
        }
        if (cmd is Scroll) {
            val epoch = Screen.currentEpoch()
            if (!valid()) return "Stopped."
            val result = if (svc.watchingReels(pkg)) svc.stepReel(cmd.direction) else svc.scroll(cmd.direction,epoch)
            return if(result.ok) "Scrolled " + cmd.direction + "." else "Scroll didn't register."
        }
        val isTextCmd = cmd is Type || cmd == Paste
        var tree = runCatching { svc.captureUiTree(220, fullLabels = isTextCmd) }.getOrNull()
            ?: return "Screen changed or protected."
        if (tree.foregroundPackage != pkg || tree.nodes.any { it.password && it.focused } || !valid()) return "Screen changed or protected."
        if (cmd == Channels) return VoiceNavigation.list(tree)
        val label = (cmd as? Tap)?.label
        val telegramRow=namedRow && label!=null && label!="chats" && VoiceNavigation.telegram(pkg)
        fun targets(view:UiTreeSnapshot,name:String)=if(telegramRow) VoiceNavigation.namedRows(view,name) else matches(view,name)
        var target = if (label != null) {
            var hits = targets(tree,label)
            for (wait in if (telegramRow) listOf(30L,55L,95L) else listOf(18L,35L)) {
                if (hits.size == 1) break
                svc.waitForWindowChange(wait)
                if (!valid()) return "Stopped."
                tree = svc.captureUiTree(220)
                if (tree.foregroundPackage != pkg || tree.nodes.any { it.password && it.focused }) return "Stopped."
                hits = targets(tree,label)
            }
            if(telegramRow) {
                if(hits.isEmpty() && VoiceNavigation.opened(tree,label)) return "$label is already open."
                // Search only a recognizable chat list, never a message thread or global results.
                for(page in 1..3) {
                    if(hits.isNotEmpty() || !valid() || tree.nodes.any { it.editable } ||
                        VoiceNavigation.rows(tree).size<3 || !svc.scroll("down",tree.epochId).ok) break
                    delay(170L)
                    if(!valid()) return "Stopped."
                    val before=VoiceNavigation.rows(tree).map { VoiceNavigation.primary(it.label) }
                    tree=svc.captureUiTree(220)
                    if(tree.foregroundPackage!=pkg || tree.nodes.any { it.password || it.editable }) return "Stopped."
                    hits=targets(tree,label)
                    if(before==VoiceNavigation.rows(tree).map { VoiceNavigation.primary(it.label) }) break
                }
                if(hits.isEmpty()) return "No exact Telegram title matched $label in the visible chats."
                if(hits.size>1) return "Several Telegram chats have that name. Which one?"
            }
            if (hits.size != 1) {
                if (hits.isEmpty() && !telegramRow && valid()) {
                    val alias = ai.skydive.agent.screen.ScreenTargetResolver.canonicalAlias(label)
                    val unifiedKind = when {
                        alias in setOf("documents", "videos", "audio", "photos", "downloads", "archives", "apks", "apps", "all files", "sd card") ->
                            ai.skydive.agent.screen.ScreenTargetResolver.TargetKind.CATEGORY_FOLDER
                        alias in setOf("reels", "profile", "messages", "search", "home") ->
                            ai.skydive.agent.screen.ScreenTargetResolver.TargetKind.NAVIGATION_TAB
                        else -> ai.skydive.agent.screen.ScreenTargetResolver.TargetKind.BUTTON
                    }
                    val unified = svc.executeUnifiedTap(
                        query = label,
                        kind = unifiedKind,
                        allowVisualOcr = true,
                        stillAllowed = ::valid
                    )
                    return unified.detail
                }
                return if (hits.isEmpty()) "No visible $label button." else "Several buttons match. Say show numbers."
            }
            hits.single()
        } else tree.nodes.singleOrNull { it.editable && it.focused && !it.password }
            ?: return "Select a text field first."
        val tool = when (cmd) { is Tap -> "tap"; is Type -> "type_text"; Paste -> "paste_text"; else -> return "Stopped." }
        if (!valid()) return "Stopped."
        // An unrelated event may advance the epoch after matching. Rebind once
        // before dispatch, never replay an action that may have reached Android.
        if (tree.epochId != Screen.currentEpoch() || svc.resolveCachedNode(target.id)!=target) {
            val fresh=svc.captureUiTree(220,fullLabels=isTextCmd)
            if (!valid() || fresh.foregroundPackage!=pkg || fresh.nodes.any { it.password && it.focused }) return "Stopped."
            val candidate = if(label!=null) targets(fresh,label).singleOrNull()
                else fresh.nodes.singleOrNull { it.editable && it.focused && !it.password }
            if(candidate==null || candidate.copy(id=target.id)!=target)
                return if(label!=null) "Which $label should I tap?" else "Select the text field first."
            tree=fresh
            target=candidate
        }
        val result = backend.call(tool,buildJsonObject {
            put("node_id",target.id)
            put("epoch_id",tree.epochId)
            if (label != null) put("label",target.label.ifBlank { target.hint.ifBlank { label } })
            if (cmd is Type) put("text",cmd.content)
        })
        if (result.isError || result.payload["executed"]?.jsonPrimitive?.booleanOrNull == false || result.payload["ok"]?.jsonPrimitive?.booleanOrNull != true)
            return when(result.payload["code"]?.jsonPrimitive?.contentOrNull) {
                "stale_epoch","changed_target","ambiguous_target" -> "Which item should I select?"
                else -> result.payload["error"]?.jsonPrimitive?.contentOrNull?.take(140) ?: "The action wasn't confirmed."
            }
        if(telegramRow && label!=null) {
            val title=VoiceNavigation.primary(target.label)
            repeat(12) {
                svc.waitForWindowChange(110L)
                if(!valid()) return "Telegram is no longer in front."
                val next=svc.captureUiTree(220,updateActionCache=false)
                if(next.foregroundPackage==pkg && VoiceNavigation.opened(next,title) &&
                    VoiceNavigation.namedRows(next,title).isEmpty()) return "$title is open in Telegram."
            }
            return "I don’t see $title in the Telegram header yet."
        }
        repeat(if(label!=null) 3 else 5) {
            svc.waitForWindowChange(if(it==0) 50L else 65L)
            if (!active()) return "Stopped."
            if (!valid()) return if (label!=null) "Tapped $label. I couldn't verify the next screen." else "I couldn't verify the field."
            val next = runCatching { svc.captureUiTree(220, fullLabels = isTextCmd, updateActionCache = false) }.getOrNull()
                ?: return if (label != null) "Tapped $label. I couldn't verify the next screen." else "I couldn't verify the field."
            if (next.foregroundPackage != pkg) return "The app changed."
            if (label != null) {
                val now = matches(next,label)
                val toggled = now.firstOrNull { n -> n.checked != target.checked }
                if (toggled != null) return if (toggled.checked) "$label turned on." else "$label turned off."
                if (now.any { n -> n.selected && !target.selected }) return "$label selected."
                if (now.isEmpty() && next.nodes.isNotEmpty()) return "Tapped $label."
            } else {
                val editor = next.nodes.singleOrNull { n -> n.focused && n.editable && !n.password &&
                    n.viewIdResourceName == target.viewIdResourceName }
                if (editor != null && editor.label != target.label && editor.label.isNotBlank()) {
                    if (cmd == Paste) return "Pasted."
                    if (cmd is Type && editor.label == cmd.content.take(2048)) return "Typed."
                }
            }
        }
        return if (label != null) "Tapped $label. No visible change yet." else "I couldn't verify the text."
    }
}

