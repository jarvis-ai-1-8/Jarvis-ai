package ai.skydive.agent.automation

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.capabilities.ContactsAndCommsHub
import ai.skydive.agent.capabilities.CrossScriptMatcher
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.core.PendingConfirmation
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.service.McpState
import ai.skydive.agent.vision.LiveScreenMemoryEngine
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

data class MessageOrder(
    val appKey: String,
    val appLabel: String,
    val candidatePackages: List<String>,
    val recipient: String,
    val messageText: String
)

data class PilotResult(
    val ok: Boolean,
    val detail: String,
    val needsConfirmation: Boolean = false,
    val method: String = "smart_pilot"
)

object SmartTaskPilot {

    private val APP_SPECS: Map<String, Pair<String, List<String>>> = linkedMapOf(
        "messenger" to ("Messenger" to listOf("com.facebook.orca", "com.facebook.mlite")),
        "facebook messenger" to ("Messenger" to listOf("com.facebook.orca", "com.facebook.mlite")),
        "fb messenger" to ("Messenger" to listOf("com.facebook.orca", "com.facebook.mlite")),
        "instagram lite" to ("Instagram Lite" to listOf("com.instagram.lite", "com.instagram.android")),
        "instagram" to ("Instagram" to listOf("com.instagram.android", "com.instagram.lite")),
        "insta" to ("Instagram" to listOf("com.instagram.android", "com.instagram.lite")),
        "whatsapp" to ("WhatsApp" to listOf("com.whatsapp", "com.whatsapp.w4b")),
        "tiktok" to ("TikTok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")),
        "telegram" to ("Telegram" to listOf("org.telegram.messenger", "org.telegram.messenger.web"))
    )

    private val MSG_TO_IN_APP_REGEX = Regex(
        """^(?:please\s+)?(?:message|send|text|dm|say)\s+(?:a\s+message\s+)?(.+?)\s+(?:to|for)\s+([^\r\n,]{1,36}?)\s+(?:inside|in|on|via|using)\s+(?:my\s+)?(facebook\s+messenger|fb\s+messenger|messenger|instagram\s+lite|instagram|insta|whatsapp|telegram)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val MSG_APP_FIRST_REGEX = Regex(
        """^(?:please\s+)?(?:in|inside|on|open)\s+(?:my\s+)?(facebook\s+messenger|fb\s+messenger|messenger|instagram\s+lite|instagram|insta|whatsapp|telegram)[,\s]+(?:and\s+)?(?:message|send|text|dm)\s+(.+?)\s+(?:to|for)\s+([^\r\n,]{1,36}?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val MSG_RECIPIENT_FIRST_REGEX = Regex(
        """^(?:please\s+)?(?:message|text|dm)\s+([^\r\n]{1,32}?)\s+(?:on|in|inside)\s+(?:my\s+)?(facebook\s+messenger|fb\s+messenger|messenger|instagram\s+lite|instagram|insta|whatsapp|telegram)\s+(?:saying\s+|that\s+)?(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val MSG_HINGLISH_REGEX = Regex(
        """^(?:my\s+)?(facebook\s+messenger|fb\s+messenger|messenger|instagram\s+lite|instagram|insta|whatsapp|telegram)\s+(?:pe|par|mein|me|में|पर)\s+(.+?)\s+(?:ko|को)\s+(.+?)\s+(?:message|msg|bhejo|send\s+karo|likho|भेजो|बोलो)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val INSTANT_BUTTON_CLICK_REGEX = Regex(
        """^(?:please\s+)?(?:click|lick|tap|press|hit|push|select)\s+(?:on\s+)?(?:the\s+|a\s+|an\s+)?(.+?)(?:\s+(?:button|btn|btton|icon|option|tab))?(?:\s+(?:on|in|inside)\s+(?:my\s+)?(?:instagram\s+lite|instagram|insta|facebook\s+lite|facebook|youtube|whatsapp|messenger|tiktok))?[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    fun parseInstantButtonClick(raw: String): String? {
        val trimmed = ScreenCommands.clean(raw)
        if (trimmed.isEmpty() || trimmed.length > 64) return null
        val low = trimmed.lowercase(Locale.US)
        if (low.contains("don't") || low.contains("do not") || low.contains("never") || low.contains(" and ") || low.contains(" then ")) return null
        val target = INSTANT_BUTTON_CLICK_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.trim() ?: return null
        val cleaned = LiveScreenMemoryEngine.normalizeButtonQuery(target)
        if (cleaned.isEmpty() || cleaned in setOf("back", "home", "it", "here", "this", "photo", "picture", "selfie")) return null
        return if (cleaned == "reel" || cleaned == "ok") cleaned else target.lowercase(Locale.US)
    }

    fun buildMessageOrder(appName: String, recipient: String, message: String, openOnly: Boolean = false): MessageOrder? {
        val key = appName.trim().lowercase(Locale.US)
        val spec = APP_SPECS[key] ?: return null
        val cleanRecipient = recipient.trim()
        val cleanMessage = message.trim()
        if (cleanRecipient.isEmpty() || (cleanMessage.isEmpty() && !openOnly)) return null
        return MessageOrder(key, spec.first, spec.second, cleanRecipient, cleanMessage)
    }

    fun parseMessageOrder(raw: String): MessageOrder? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val low = trimmed.lowercase(Locale.US)
        if (low.contains("don't") || low.contains("never") || low.contains("mat bhejo")) return null

        fun build(appRaw: String, recipientRaw: String, msgRaw: String): MessageOrder? {
            val key = appRaw.trim().lowercase(Locale.US)
            val spec = APP_SPECS[key] ?: return null
            val recipient = recipientRaw.trim().trim('"', '\'', ',', '.')
            val message = msgRaw.trim().trim('"', '\'', ',', '.')
                .replace(Regex("^(?:saying|that|message)\\s+", RegexOption.IGNORE_CASE), "")
                .trim()
            if (recipient.length < 2 || message.isEmpty()) return null
            return MessageOrder(key, spec.first, spec.second, recipient, message)
        }

        MSG_TO_IN_APP_REGEX.matchEntire(trimmed)?.let { m ->
            return build(m.groupValues[3], m.groupValues[2], m.groupValues[1])
        }
        MSG_APP_FIRST_REGEX.matchEntire(trimmed)?.let { m ->
            return build(m.groupValues[1], m.groupValues[3], m.groupValues[2])
        }
        MSG_RECIPIENT_FIRST_REGEX.matchEntire(trimmed)?.let { m ->
            return build(m.groupValues[2], m.groupValues[1], m.groupValues[3])
        }
        MSG_HINGLISH_REGEX.matchEntire(trimmed)?.let { m ->
            return build(m.groupValues[1], m.groupValues[2], m.groupValues[3])
        }
        return null
    }

    /**
     * Sub-20ms instant click for commands like "click OK button", "tap Allow", "click on the reel button".
     * Verifies cached nodeId still matches label & position before tapping so stale RAM snapshots
     * can never click the wrong feed item after a background captureUiTree()!
     */
    fun executeInstantButtonClick(
        context: Context,
        buttonLabel: String
    ): PilotResult {
        if (!AutomationSettings.isEnabled(context, AutomationFeature.SCREEN_CONTROL)) {
            return PilotResult(false, "Screen Reading & Tapping is disabled (enable in Automation Studio on the full edition).")
        }
        if (McpState.mode.value == AgentMode.PAUSE) {
            return PilotResult(false, "Screen control is paused. Resume to allow taps.")
        }
        val svc = SkydiveAccessibilityService.instance
            ?: return PilotResult(false, "Turn on Screen Control in Permissions so I can click '$buttonLabel'.")

        if (McpState.mode.value != AgentMode.ACT) return PilotResult(false, "Switch to Act mode to tap.")
        val tree = runCatching { svc.captureUiTree(120) }.getOrNull() ?: return PilotResult(false, "Private or unavailable screen.")
        val effective = SemanticNodeScorer.resolveEffectiveQuery(tree.foregroundPackage, buttonLabel)
        val normBtn = LiveScreenMemoryEngine.normalizeButtonQuery(effective)
        if (ScreenCommands.isSend(buttonLabel) || ScreenCommands.isSend(effective)) {
            val send = svc.clickSendButtonReliable()
            return PilotResult(send.ok, send.detail, method = send.method)
        }
        val isReels = normBtn in setOf("reel", "reels")
        val targetNode = if (isReels) ScreenCommands.reelsTab(tree) else {
            val matches = tree.nodes.filter {
                !it.password && !it.editable && it.clickable && it.label.isNotBlank() &&
                    LiveScreenMemoryEngine.normalizeButtonQuery(it.label) == normBtn &&
                    (!ScreenCommands.isChatControl(normBtn) || !ScreenCommands.shared(it)) &&
                    MistakeRuleEngine.scoreAdjustment(tree.foregroundPackage, effective, it) > -500
            }
            if (matches.size > 1) return PilotResult(false, "Several controls match. Say “show numbers” to choose one.")
            matches.singleOrNull()
        }
        if (targetNode != null) {
            val result = svc.tapSnapshot(tree, targetNode)
            return PilotResult(result.ok, result.detail, method = result.method)
        }
        if (isReels) return PilotResult(false, "I couldn't identify one $buttonLabel target. Please show the tab or use a numbered button.")
        val direct = svc.tapByText(effective, exact = true, expectedEpoch = tree.epochId)
        return PilotResult(direct.ok, direct.detail, method = direct.method)
    }

    /**
     * Smooth, verified autonomous messaging pilot for Messenger, Instagram, WhatsApp & Telegram.
     */
    fun executeMessageOrder(context: Context, order: MessageOrder, autoSend: Boolean = false, explicitGroup:Boolean=false, current:()->Boolean={true}): PilotResult {
        if (order.candidatePackages.any { ai.skydive.agent.core.JarvisPolicy.protected(context, it, order.appLabel) })
            return PilotResult(false, "Private app blocked.")
        if (!AutomationSettings.isEnabled(context, AutomationFeature.MESSENGER_AUTOMATION)) {
            val draft = ContactsAndCommsHub.openSocialMessageDraft(
                context = context,
                appKey = order.appKey,
                recipient = order.recipient,
                message = order.messageText
            )
            return PilotResult(
                ok = draft.ok,
                detail = draft.detail,
                needsConfirmation = false,
                method = "play_safe_draft"
            )
        }
        if (McpState.mode.value == AgentMode.PAUSE) {
            return PilotResult(false, "Screen control is paused. Resume to continue.")
        }
        val svc = SkydiveAccessibilityService.instance
            ?: return PilotResult(false, "Turn on Screen Control in Permissions so I can message ${order.recipient} in ${order.appLabel}.")

        val pm = context.packageManager
        val pkg = order.candidatePackages.firstOrNull { it == SkydiveAccessibilityService.foregroundPackage() }
            ?: order.candidatePackages.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            ?: return PilotResult(false, "${order.appLabel} is not installed on this phone.")

        val curFg = SkydiveAccessibilityService.foregroundPackage()
        if (!curFg.equals(pkg, ignoreCase = true)) {
            val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            } ?: return PilotResult(false, "Couldn't open ${order.appLabel}.")
            ai.skydive.agent.voice.LaunchAudioProtection.arm()
            SkydiveAccessibilityService.markExpectedTransition(pkg, 5_000L)
            runCatching { context.startActivity(launch) }
            if (!svc.awaitPackageReadyBlocking(pkg, maxWaitMs = 1_600L)) return PilotResult(false, "Could not verify the messaging app.")
        }

        fun composer(tree:UiTreeSnapshot) = if (explicitGroup) WhatsAppGroup.composer(tree,pkg,order.recipient)
            else ScreenCommands.verifiedComposer(tree,pkg,order.recipient)
        fun rows(tree:UiTreeSnapshot) = if (!explicitGroup) ScreenCommands.recipientRows(tree,order.recipient,.12f)
            else tree.nodes.filter { n -> !n.editable && !n.password && !n.scrollable &&
                n.topPx >= tree.screenHeight*.12f && n.bottomPx <= tree.screenHeight*.94f &&
                n.label.substringBefore('\n').trim().equals(order.recipient,true) &&
                !Regex("(?i)preview|snippet|message_text").containsMatchIn(n.viewIdResourceName) }
        fun active() = current() && SkydiveAccessibilityService.foregroundPackage() == pkg &&
            McpState.mode.value == AgentMode.ACT && !ai.skydive.agent.core.JarvisPolicy.asleep(context) &&
            !ai.skydive.agent.core.JarvisPolicy.protected(context, pkg) &&
            AutomationSettings.isEnabled(context, AutomationFeature.MESSENGER_AUTOMATION)
        val changed = PilotResult(false, "The conversation changed. Please open the intended chat.")
        val ambiguous = PilotResult(false, "More than one conversation matches. Please open the exact chat.")
        val existing = svc.captureUiTree(120, fullLabels = true)
        if (existing.foregroundPackage != pkg) return changed
        val inChat = composer(existing) != null
        if (!inChat && !active()) return changed
        if (!inChat && BackNavigation.inChat(existing)) {
            val result=BackNavigation.perform(context,BackNavigation.Target.CHAT,pkg)
            if (!result.ok) return PilotResult(false,result.detail)
            val fresh = svc.captureUiTree(90,fullLabels=true)
            if(fresh.foregroundPackage!=pkg || BackNavigation.inChat(fresh) || fresh.nodes.isEmpty())
                return PilotResult(false,"Open the chat list so I can look for ${order.recipient}.")
        }
        // Never let a failed tap trigger a series of fuzzy taps into unrelated tabs.
        var list = if (inChat) existing else svc.captureUiTree(150, fullLabels = true)
        if (!inChat && pkg.contains("instagram") && list.nodes.none { isSearchBox(it, list) }) {
            val inbox = list.nodes.filter { n ->
                !n.password && !n.editable && !ScreenCommands.shared(n) && n.clickable &&
                    (n.viewIdResourceName.substringAfterLast('/') in setOf("action_bar_inbox_button", "direct_inbox_tab") ||
                        n.label.trim().lowercase() in setOf("direct", "inbox", "messages", "chats"))
            }
            if (inbox.size > 1) return ambiguous
            inbox.singleOrNull()?.let {
                if (!active() || list.foregroundPackage != pkg || !svc.tapSnapshot(list, it).ok) return changed
                svc.waitForWindowChange(420L)
                list = svc.captureUiTree(150, fullLabels = true)
            }
        }
        var openedChat = inChat
        if (!inChat) {
            if (!active() || list.foregroundPackage != pkg) return changed
            val contacts = rows(list)
            if (contacts.size > 1) return ambiguous
            if (contacts.size == 1) {
                openedChat = svc.tapSnapshot(list, contacts.single()).ok
                if (!openedChat) return changed
            } else {
                val initialBox = list.nodes.singleOrNull { isSearchBox(it, list) }
                if (initialBox == null) {
                    val searchButton = list.nodes.singleOrNull {
                        it.clickable && !it.editable && !it.password && !ScreenCommands.shared(it) &&
                            it.topPx < list.screenHeight * .35f &&
                            (it.viewIdResourceName.substringAfterLast('/') in setOf("menu_search", "menuitem_search", "search_button") ||
                                it.label.trim().lowercase() in searchLabels)
                    } ?: return PilotResult(false, "Open the chat search field so I can find the exact person.")
                    if (!active() || !svc.tapSnapshot(list, searchButton).ok) return changed
                }
                val searchEnd = SystemClock.uptimeMillis() + 1400L
                var searchTree = svc.captureUiTree(100)
                while (searchTree.nodes.none { isSearchBox(it, searchTree) } && SystemClock.uptimeMillis() < searchEnd) {
                    if (!active() || searchTree.foregroundPackage != pkg) return changed
                    svc.waitForWindowChange(45L)
                    searchTree = svc.captureUiTree(100)
                }
                val search = searchTree.nodes.singleOrNull { isSearchBox(it, searchTree) }
                if (!active() || searchTree.foregroundPackage != pkg || search == null ||
                    !svc.typeText(search.id, order.recipient, false, searchTree.epochId).ok)
                    return PilotResult(false, "I couldn't verify the search field.")
                val deadline = SystemClock.uptimeMillis() + 1800L
                var previous: UiNodeSnapshot? = null
                while (SystemClock.uptimeMillis() < deadline && !openedChat) {
                    svc.waitForWindowChange(50L)
                    val results = svc.captureUiTree(150, fullLabels = true)
                    if (!active() || results.foregroundPackage != pkg) return changed
                    val rows = rows(results)
                    if (rows.size > 1) return ambiguous
                    val row = rows.singleOrNull()
                    // Re-read the result after layout settles. Never use an old search row's coordinates.
                    if (row != null && previous?.let { it.label == row.label && it.topPx == row.topPx &&
                            it.leftPx == row.leftPx && it.viewIdResourceName == row.viewIdResourceName } == true) {
                        openedChat = svc.tapSnapshot(results, row).ok
                        if (!openedChat) return changed
                    }
                    previous = row
                }
            }
        }

        if (!openedChat) {
            return PilotResult(false, "Opened ${order.appLabel}, but couldn't find '${order.recipient}' automatically. Tap their chat and tell me again.")
        }

        val deadline = SystemClock.uptimeMillis() + 2000L
        var composerTree = svc.captureUiTree(120, fullLabels = true)
        while (SystemClock.uptimeMillis() < deadline && composerTree.foregroundPackage == pkg &&
            composer(composerTree) == null) {
            svc.waitForWindowChange(45L)
            composerTree = svc.captureUiTree(120, fullLabels = true)
        }
        val composerNode = composer(composerTree)
            ?: return PilotResult(false, "I couldn't verify the chat title, type and message box. Nothing was sent.")
        if (!active()) return changed
        if (order.messageText.isEmpty())
            return PilotResult(true, "Opened the chat with ${order.recipient}.", method = "verified_chat")
        if (McpState.mode.value == ai.skydive.agent.core.AgentMode.GUIDE) {
            McpState.notifyCursorPoint(composerNode.centerX, composerNode.centerY, press = false, travelMs = 50L, label = "Message box")
            return PilotResult(true, "Highlighted the message box for ${order.recipient} (Guide mode).")
        }
        run {
            McpState.notifyCursorPoint(composerNode.centerX, composerNode.centerY, press = true, travelMs = 50L, label = "Typing message")
        }
        if (!active()) return changed
        if (explicitGroup && composerNode.label.isNotBlank() && composerNode.label != composerNode.hint &&
            composerNode.label.lowercase() !in setOf("message","संदेश","मैसेज"))
            return PilotResult(false,"There is already a draft. I left it unchanged.")
        val typed = svc.typeText(composerNode.id, order.messageText, submit = false, expectedEpoch = composerTree.epochId)
        if (!typed.ok) {
            return PilotResult(false, "Opened ${order.recipient}'s chat in ${order.appLabel}, but couldn't focus the message box.")
        }

        if (autoSend) {
            svc.waitForWindowChange(110L)
            val check = svc.captureUiTree(120, fullLabels = true)
            val draft = composer(check)
            if (!active() || draft == null || draft.label.trim() != order.messageText.trim())
                return PilotResult(false, "I couldn't verify the exact draft and recipient. Check them before sending.")
            val sendRes = svc.clickSendButtonReliable(expectedDraft=order.messageText, expectedPackage=pkg, expectedEpoch=check.epochId)
            return if (sendRes.ok) {
                PilotResult(true, "Tapped Send for \"${order.messageText}\" to ${order.recipient} on ${order.appLabel}.")
            } else {
                PilotResult(false, "Typed \"${order.messageText}\" to ${order.recipient} in ${order.appLabel}, but couldn't tap Send automatically.")
            }
        }

        return PilotResult(true, "Draft ready for ${order.recipient}. Check it, then say “click Send”.", needsConfirmation = true)
    }

    private val searchLabels = setOf("search", "search chats", "ask meta ai or search", "खोजें", "सर्च")
    private fun isSearchBox(node: UiNodeSnapshot, tree: UiTreeSnapshot): Boolean =
        node.editable && !node.password && node.topPx < tree.screenHeight * .35f &&
            (node.viewIdResourceName.substringAfterLast('/').contains("search", true) ||
                node.hint.trim().lowercase() in searchLabels || node.label.trim().lowercase() in searchLabels)
}
