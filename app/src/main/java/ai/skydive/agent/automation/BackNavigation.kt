package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.brain.InboxReview
import ai.skydive.agent.brain.JarvisContextMemory
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.service.McpState
import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo

/** Navigate only from the observed screen. Never use a coordinate or a blind series of Back events. */
internal object BackNavigation {
    enum class Target { ONE, CHAT, PLAYER }
    private val chatApps=setOf("com.whatsapp","com.whatsapp.w4b","com.facebook.orca","com.facebook.mlite","com.instagram.android","com.instagram.lite","org.telegram.messenger","org.telegram.messenger.web")
    private val one=Regex("""(?:go back|navigate back|back|बैक|पीछे|वापस|wapas|vapas|piche|peeche|एक कदम पीछे|एक बार बैक)(?: (?:ho|हो|होजाओ|ho jao|हो जाओ|जाओ|जा|jao|चलो|chalo|करो|कर दो|karo|kar do|now|once))?""")
    private val subject=Regex("""(?:this |the |current |इस |ये |is |iss |उस )?(chat|chats|conversation|चैट|चेट|reels?|shorts?|रील्स?|रील|शॉर्ट्स|video|वीडियो)""")
    private val leave=Regex("""(?:(?:से|se|के|ke) )?(?:बाहर|bahar|baahar|बैक|back|वापस|wapas) (?:निकलो|निकालो|निकल जाओ|निकाल दो|निकाल देना|niklo|nikal jao|nikalo|nikal do|ho|हो|जाओ|आओ|चलो|jao|aao|chalo|करो|karo|कर दो|kar do)""")
    private val prefix=Regex("""^(?:(?:hey|jarvis|जार्विस|अब|ab|please|प्लीज|चलो|chalo|okay) )+""")
    fun parse(raw:String):Target? {
        val q=raw.lowercase().replace(Regex("""[,.!?।\s]+""")," ").trim().replaceFirst(prefix,"").removeSuffix(" please")
        if(one.matches(q) || q in setOf("बाहर निकलो","bahar niklo","go one step back","go back once","एक बार वापस जाओ")) return Target.ONE
        val item=subject.find(q) ?: return null
        val before=q.substring(0,item.range.first).trim()
        val after=q.substring(item.range.last+1).trim()
        if (!(before in setOf("go back from","get out of","come out of","exit","close","back out of","return from") && after.isEmpty()) &&
            !(before.isEmpty() && (leave.matches(after) || after in setOf("बंद करो","बंद कर दो","ko band kar do","को बंद कर दो","se niklo","से निकलो")))) return null
        return if(item.groupValues[1] in setOf("chat","chats","conversation","चैट","चेट")) Target.CHAT else Target.PLAYER
    }

    fun inChat(tree:UiTreeSnapshot) = tree.foregroundPackage in chatApps && tree.nodes.any {
        it.editable && !it.password && it.topPx >= tree.screenHeight*.24f &&
            !it.viewIdResourceName.contains("search",true) && !it.hint.contains("search",true)
    }
    private fun keyboard(svc:SkydiveAccessibilityService) = runCatching {
        svc.windows.any { it.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    }.getOrDefault(false)

    @Synchronized fun perform(c:Context, target:Target, expectedPackage:String?=null, current:()->Boolean={true}):PilotResult {
        val svc=SkydiveAccessibilityService.instance ?: return PilotResult(false,"Enable Screen Control first.")
        val pkg=SkydiveAccessibilityService.foregroundPackage()
        fun safe()=current() && !JarvisPolicy.sleeping && McpState.mode.value==AgentMode.ACT &&
            !c.getSystemService(KeyguardManager::class.java).isDeviceLocked &&
            SkydiveAccessibilityService.foregroundPackage()==pkg && !JarvisPolicy.protected(c,pkg)
        if(pkg.isBlank() || pkg==c.packageName || (expectedPackage!=null && pkg!=expectedPackage) || !safe())
            return PilotResult(false,"I can’t navigate this screen. Open the app and check that JARVIS AI is active.")
        val playerRunning=McpState.reelsAutoScrollRunning.value
        val tree=svc.captureUiTree(110,fullLabels=true)
        if(tree.foregroundPackage!=pkg || !safe()) return PilotResult(false,"The app changed. I stopped.")
        val chat=inChat(tree)
        if(target==Target.CHAT && !chat) return PilotResult(false,"I can’t verify an open conversation.")
        if(target==Target.PLAYER && (PlaybackControl.reelApp(pkg)==null || chat ||
            (!playerRunning && !svc.viewerVisible(tree) && !svc.hasVisibleVideoControls(tree))))
            return PilotResult(false,"I can’t verify the video player. Say “go back” for one step.")
        svc.stopScrolling()
        InboxReview.clear()
        JarvisContextMemory.clear()
        McpState.clearCursor()
        val exitChat=target==Target.CHAT || (target==Target.ONE && chat)
        val arrow=tree.nodes.filter { n -> n.clickable && !n.editable && !n.password &&
            n.topPx < tree.screenHeight*.19f &&
            (n.centerX < tree.screenWidth*.28f || n.centerX > tree.screenWidth*.72f) &&
            (n.label.lowercase().trim() in setOf("back","go back","navigate up","वापस","पीछे") ||
                n.viewIdResourceName.substringAfterLast('/') in setOf("back","back_button","navigate_up","action_bar_back")) }
            .minByOrNull { it.centerX }
        val useArrow=arrow!=null && (exitChat || target==Target.PLAYER)
        val ime=exitChat && !useArrow && keyboard(svc)
        if(!safe()) return PilotResult(false,"Navigation cancelled.")
        val result=if(useArrow) svc.tapSnapshot(tree,arrow!!) else svc.performGlobal("back",tree.epochId)
        if(!result.ok) return PilotResult(false,result.detail)
        if(!exitChat && target!=Target.PLAYER) return PilotResult(true,"Back requested.")
        var mayDismissKeyboard=ime
        val deadline=SystemClock.elapsedRealtime()+1250
        while(current() && !JarvisPolicy.sleeping && SystemClock.elapsedRealtime()<deadline) {
            svc.waitForWindowChange(70L)
            val fg=SkydiveAccessibilityService.foregroundPackage()
            if(fg!=pkg) return PilotResult(expectedPackage==null && fg.isNotBlank(),"The foreground app changed.")
            if(!safe()) break
            val next=svc.captureUiTree(110,fullLabels=true)
            if(next.foregroundPackage!=pkg || next.nodes.isEmpty()) continue
            if(exitChat && !inChat(next)) return PilotResult(true,"Out of the chat.")
            if(!exitChat && !svc.viewerVisible(next) && !svc.hasVisibleVideoControls(next))
                return PilotResult(true,"Out of the player.")
            if(mayDismissKeyboard && !keyboard(svc) && inChat(next)) {
                mayDismissKeyboard=false
                val sameHeader=tree.nodes.any { a -> a.topPx<tree.screenHeight*.2f && a.label.length>1 && !a.clickable &&
                    next.nodes.any { b -> b.topPx<next.screenHeight*.2f && !b.clickable && b.label==a.label } }
                if(sameHeader && safe() && !svc.performGlobal("back",next.epochId).ok) break
            }
        }
        return PilotResult(false,"I couldn't verify the previous screen. I stopped to avoid an extra tap.")
    }
}
