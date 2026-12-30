package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.core.*
import ai.skydive.agent.security.SafetyFloorAndTaintGuard as Safety
import ai.skydive.agent.service.McpState
import ai.skydive.agent.voice.StandaloneTools
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.delay

internal object PromptHandoff {
    const val PACKAGE = "com.openai.chatgpt"
    data class Request(val prompt: String, val send: Boolean)
    private val opening = Regex("""(?i)^(?:please )?(?:open (?:the )?chat ?gpt(?: app)?|(?:chat ?gpt|चैट ?जीपीटी) (?:open karo|open kar do|खोलो|खोल दो|ओपन करो|ओपन कर दो))[, ]+(?:(?:and|aur|और|then) )?(.+)$""")
    private val prepare = Regex("""(?i)^(?:make|create|draft|prepare|write|type|enter|paste|give|send|submit)(?: it| chat ?gpt)? (?:a |the |this )?prompt(?: to| for| saying)?[ :]+(.+)$""")
    private val ask = Regex("""(?i)^(?:ask|prompt|tell) (?:it|chat ?gpt) to (.+)$""")
    private val hindi = Regex("""(?i)^(.+?) (?:banane ka|banane ke liye|बनाने का|बनाने के लिए) (?:prompt|प्रॉम्प्ट) (send kar do|send karo|bhejo|भेजो|भेज दो|सेंड कर दो|ready kar do|likho|लिखो|तैयार करो)$""")
    private val draftOnly = Regex("""(?i)\b(?:draft only|do not send(?: it)?|don't send(?: it)?|do not submit(?: it)?|don't submit(?: it)?|without sending|send mat karna|send mat karo|sirf draft|prompt ready)\b|मत भेज(?:ना|ो)?|मत करना""")
    private val tail = Regex("""(?i)[, ]+(?:and |but )?(?:draft only|do not send(?: it)?|don't send(?: it)?|do not submit(?: it)?|don't submit(?: it)?|without sending|send mat karna|send mat karo|sirf draft|prompt ready|मत भेज(?:ना|ो)?|and send(?: it)?|and submit(?: it)?|send it|submit it)$""")
    private val tailSend = Regex("""(?i)[, ]+(?:and (?:send|submit)(?: it)?|(?:send|submit) it)$""")
    private val clickSend=Regex("""(?i)[, ]+(?:(?:and then|then|and|aur|और|फिर) )?(?:(?:click|tap|press|hit)(?: on)? (?:the )?(?:send(?: button)?|submit|it)|(?:send|सेंड)(?: button| बटन)?(?: पर| पे| pe)? (?:click|क्लिक|tap|टैप) (?:करो|कर दो|karo|kar do)|(?:send|सेंड) (?:करो|कर दो|karo|kar do)|भेज दो|भेजो)$""")
    private val localMake=Regex("""(?i)^(.+?)(?: (?:banane|बनाने))? (?:ka|ke liye|का|के लिए) (?:prompt|प्रॉम्प्ट) (?:banao|बनाओ|बना दो|bana do|लिखो|likho|bhejo|भेजो|भेज दो|send kar do|send karo)$""")
    fun parse(text: String, pkg:String=""): Request? {
        val normalized=text.trim().replace(Regex("""\s+""")," ").trimEnd('.','!','।')
            .replaceFirst(Regex("""(?i)^(?:chat ?gpt|चैट ?जीपीटी) (?:में|me|mein|खोलकर|open karke|ओपन करके) """),"open ChatGPT and ")
        val body=opening.matchEntire(normalized)?.groupValues?.get(1)
            ?: normalized.takeIf { pkg==PACKAGE } ?: return null
        val noSend = draftOnly.containsMatchIn(body) || Regex("""(?i)(?:^| )(?:मत|नहीं|mat|nahi|never|don't|do not)(?: |$)""").containsMatchIn(body)
        val clicked=clickSend.containsMatchIn(body)
        val clean = body.replace(tail,"").let { if(hindi.matches(it)) it else it.replace(clickSend,"") }.trim()
        val make=localMake.matchEntire(clean)
        val localized = hindi.matchEntire(clean)
        val en = prepare.matchEntire(clean) ?: ask.matchEntire(clean)
        val prompt = when {
            make != null -> "Create " + make.groupValues[1]
            localized != null -> "Create " + localized.groupValues[1]
            en != null -> en.groupValues[1]
            else -> return null
        }.trim()
        if (prompt.length !in 1..1500) return null
        val send = !noSend && (Regex("""(?i)^(?:send|submit|ask|prompt|tell|give) """).containsMatchIn(body) ||
            clicked || tailSend.containsMatchIn(body) ||
            localized?.groupValues?.get(2)?.lowercase() in setOf("send kar do","send karo","bhejo","भेजो","भेज दो","सेंड कर दो"))
        val content=if (Regex("""(?i)^(?:make|create|prepare) (?:a |the )?prompt for """).containsMatchIn(clean))
            "Create "+prompt else prompt
        return Request(content,send)
    }

    private val hint = Regex("""(?i)(?:ask anything|message chatgpt|ask chatgpt|message chat gpt|कुछ भी पूछें|चैटजीपीटी को संदेश भेजें)[.…]*""")
    internal fun editor(tree: UiTreeSnapshot): UiNodeSnapshot? {
        if (tree.foregroundPackage != PACKAGE || tree.nodes.any { it.password }) return null
        return tree.nodes.singleOrNull { it.editable }?.takeIf { node ->
            node.leftPx >= 0 && node.rightPx <= tree.screenWidth &&
                node.topPx >= tree.screenHeight * .24f && node.bottomPx <= tree.screenHeight &&
                node.rightPx > node.leftPx && node.bottomPx > node.topPx && !node.scrollable &&
                (hint.matches(node.hint) || hint.matches(node.label) ||
                    node.viewIdResourceName.substringAfterLast('/') in setOf("composer","message_input","prompt_input","composer_input") ||
                    tree.nodes.any { hint.matches(it.label) && it.centerX in node.leftPx.toFloat()..node.rightPx.toFloat() &&
                        it.centerY in node.topPx.toFloat()..node.bottomPx.toFloat() })
        }
    }

    suspend fun run(request: Request, active: () -> Boolean): String {
        val svc = Screen.instance ?: return "Enable Screen Control first."
        fun allowed() = active() && !StandaloneTools.blocked() && McpState.mode.value == AgentMode.ACT &&
            !JarvisPolicy.asleep(svc) && !JarvisPolicy.protected(svc,PACKAGE) &&
            AutomationSettings.isEnabled(svc,AutomationFeature.SCREEN_CONTROL) &&
            !svc.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked &&
            svc.getSystemService(android.os.PowerManager::class.java).isInteractive
        if (!allowed() || Safety.evaluateAction("type_text", typedText=request.prompt).decision != Safety.GateDecision.ALLOW)
            return "I couldn't safely enter this prompt."
        val origin = Screen.foregroundPackage()
        if (origin != PACKAGE) {
            val intent = svc.packageManager.getLaunchIntentForPackage(PACKAGE) ?: return "ChatGPT isn't available on this phone."
            if (intent.component?.packageName != PACKAGE || !allowed()) return "I couldn't verify ChatGPT."
            Screen.markExpectedTransition(PACKAGE,4500L)
            if (runCatching { svc.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure)
                return "I couldn't open ChatGPT."
        }
        fun recycleNode(n: android.view.accessibility.AccessibilityNodeInfo) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                @Suppress("DEPRECATION")
                runCatching { n.recycle() }
            }
        }
        val end = SystemClock.elapsedRealtime() + 4800L
        var entered = false
        while (allowed() && SystemClock.elapsedRealtime() < end) {
            val pkg = Screen.foregroundPackage()
            if (pkg != PACKAGE) {
                if (entered || pkg != origin) return "The app changed. I stopped."
                delay(40)
                continue
            }
            entered = true
            val tree = runCatching { svc.captureUiTree(220) }.getOrNull() ?: return "I couldn't verify the ChatGPT editor."
            val field = editor(tree)
            if (field == null) { delay(45); continue }
            val epoch = tree.epochId
            fun sameApp() = allowed() && Screen.foregroundPackage() == PACKAGE && Screen.currentEpoch() == epoch
            // Check the live editor, not its display label. A placeholder may itself be typed text.
            val root = svc.activeWindowRoot() ?: return "I couldn't verify the ChatGPT editor."
            var seen = 0
            var isBlank = false
            var count = 0
            var truncated = false
            fun checkBlank(): Boolean {
                if (runCatching { root.packageName?.toString() }.getOrNull() != PACKAGE) return false
                fun visit(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
                    if (++count > 450 || depth > 32) { truncated = true; return }
                    val secure = runCatching { Safety.isSecureOrPasswordNode(n) }.getOrDefault(true)
                    if (secure) return
                    val visible = runCatching { n.isVisibleToUser }.getOrDefault(false)
                    val editable = runCatching { n.isEditable }.getOrDefault(false)
                    if (visible && editable) {
                        seen++
                        val r = android.graphics.Rect().also { runCatching { n.getBoundsInScreen(it) } }
                        isBlank = runCatching {
                            n.packageName?.toString() == PACKAGE && n.isEnabled &&
                                r.contains(field.centerX.toInt(), field.centerY.toInt()) &&
                                (n.isShowingHintText || n.text.isNullOrEmpty())
                        }.getOrDefault(false)
                    }
                    val cc = runCatching { n.childCount }.getOrDefault(0).coerceAtMost(80)
                    for (i in 0 until cc) {
                        if (truncated) break
                        val child = runCatching { n.getChild(i) }.getOrNull() ?: continue
                        try { visit(child, depth + 1) } finally { recycleNode(child) }
                    }
                }
                visit(root, 0)
                return !truncated && seen == 1 && isBlank
            }
            val verifiedBlank = try { checkBlank() } finally { recycleNode(root) }
            if (!verifiedBlank) {
                return if (!truncated && seen == 1) "I left the existing ChatGPT field untouched."
                else "I couldn't verify a blank ChatGPT editor."
            }
            if (!sameApp()) return "The screen changed. I stopped."
            val typed = svc.typeText(field.id,request.prompt,false,epoch)
            if (!typed.ok) return "I couldn't enter the prompt."
            repeat(35) {
                svc.waitForWindowChange(40L)
                if (!sameApp()) return "I stopped before sending."
                val after = runCatching { svc.captureUiTree(220,fullLabels=true,updateActionCache=false) }.getOrNull()
                    ?: return "I stopped before sending."
                if (after.epochId != epoch || after.foregroundPackage != PACKAGE) return "I stopped before sending."
                val actual = after.nodes.singleOrNull { it.editable && !it.password }
                if (actual == null || actual.label != request.prompt ||
                    actual.viewIdResourceName != field.viewIdResourceName) return@repeat
                if (!request.send || !AgentPrefs.isHandsFreeQuickSendEnabled(svc))
                    return "Your prompt is ready in ChatGPT. I left it unsent."
                if (!sameApp()) return "I stopped before sending."
                // Compose may expose the text before the voice icon changes to Send.
                val sent = svc.clickSendButtonReliable(expectedDraft=request.prompt,expectedPackage=PACKAGE,expectedEpoch=epoch)
                if(!sent.ok && sent.method=="click_send" && sent.detail.startsWith("Could not find an active Send")) return@repeat
                if(!sent.ok) return "The prompt is in the editor. I didn’t see it in the chat."
                // Never repeat a submitted prompt if the UI is slow.
                repeat(18) {
                    svc.waitForWindowChange(55L)
                    if(!allowed() || Screen.foregroundPackage()!=PACKAGE) return "I haven’t seen the prompt appear in the chat yet."
                    val next=svc.captureUiTree(220,fullLabels=true,updateActionCache=false)
                    if(next.foregroundPackage==PACKAGE && next.nodes.none { it.password } &&
                        next.nodes.any { !it.editable && it.label.trim()==request.prompt } &&
                        next.nodes.none { it.editable && it.label==request.prompt })
                        return "Your prompt appeared in the ChatGPT conversation."
                }
                return "I haven’t seen the prompt appear in the chat yet."
            }
            return "I couldn't verify the exact ChatGPT draft. Nothing was sent."
        }
        return "I couldn't verify a blank ChatGPT prompt field."
    }
}
