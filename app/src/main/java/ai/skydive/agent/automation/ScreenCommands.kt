package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot

object ScreenCommands {
    private val repeated = Regex("""^(?:(?:click|tap|tac|tack|press)[,\s]+)+""", RegexOption.IGNORE_CASE)
    private val reels = Regex("""(?:open|select|tap|click|press|go to) (?:on )?(?:the )?(?:instagram )?reels?(?: (?:option|tab|button|icon))?(?: (?:on|in) instagram)?""")
    private val send = Regex("""(?:click (?:on )?)?(?:the )?send(?: it| now| message| sms| mms)?(?: button| icon)?""")
    private val sendLabels = setOf("send", "send message", "send prompt", "send sms", "send mms", "send by sim", "भेजें", "सेंड", "पठाउनुहोस्")
    internal fun sendControl(id: String, text: String, description: String): Boolean {
        val labels = listOf(text, description).map { it.trim().lowercase().removeSuffix(" button") }
            .filter { it.isNotBlank() }
        // A dual-purpose voice/send control must positively identify its current action.
        if (labels.isNotEmpty()) return labels.all { it in sendLabels }
        return id.substringAfterLast('/').lowercase() in setOf(
            "send", "row_thread_composer_button_send", "row_thread_composer_send_button_container",
            "row_thread_composer_send_button_icon", "direct_text_send_button", "send_message_button",
            "send_button", "composer_send", "btn_send", "msg_send", "ib_send", "send_btn",
            "compose_send", "send_msg_button")
    }
    fun clean(text: String) = text.trim().replaceFirst(repeated, "click ")
    fun isSend(text: String) = clean(text).lowercase().trimEnd('.', '?', '!', '।').let {
        send.matches(it) || it in setOf("click send it","click send message","click भेजें","भेजें","सेंड","पठाउनुहोस्","सेंड करो","भेज दो","send kar do","click on send","click on the send button")
    }
    fun isReels(text: String) = reels.matches(clean(text).lowercase().trimEnd('.', '?', '!'))
    fun isNumber(text: String) = Regex("""(?i)(?:open (?:whatsapp|messenger) (?:and )?)?(?:analy[sz]e (?:the )?screen and )?(?:tell me|read|show me|what is) (?:the |a )?(?:phone |mobile )?number(?: on (?:my |the )?screen)?[?.!]*""").matches(text.trim())
    fun isClick(text: String) = clean(text).startsWith("click ", true)
    private val tabLabel = Regex("""(?:reels?|shorts|clips|रील्स|रील|शॉर्ट्स)(?:[, ]+(?:tab|button|selected|\d+ of \d+))*""")
    private val tabId = Regex("""(?:.*_)?(?:(?:reels?|shorts|clips)_tab|tab_(?:reels?|shorts|clips))(?:_.*)?""")

    fun reelsTab(tree: UiTreeSnapshot): UiNodeSnapshot? {
        if (InstagramVoice.instagram(tree.foregroundPackage)) return InstagramVoice.tab(tree, InstagramVoice.Action.REELS)
        val targets = tree.nodes.mapNotNull { n ->
            if (n.editable || n.password || n.scrollable || n.centerX !in 0f..tree.screenWidth.toFloat() ||
                n.centerY !in 0f..tree.screenHeight.toFloat()) return@mapNotNull null
            val label = n.label.trim().lowercase()
            val id = n.viewIdResourceName.substringAfterLast('/').lowercase()
            val hasId = tabId.matches(id)
            if (label.isNotEmpty() && !tabLabel.matches(label) && label != id) return@mapNotNull null
            if (!hasId && (!tabLabel.matches(label) || n.centerY < tree.screenHeight * .72f)) return@mapNotNull null
            if (id.contains("profile") || id.contains("avatar")) return@mapNotNull null
            n to ((if (hasId) 4 else 0) + (if (n.clickable) 2 else 0) + (if (label.isNotBlank()) 1 else 0))
        }
        val score = targets.maxOfOrNull { it.second } ?: return null
        val tied = targets.filter { it.second == score }
        return tied.singleOrNull()?.first
            ?: tied.filter { it.first.clickable }.singleOrNull()?.first
    }

    private val chat = Regex("""(?i)^click (?:on )?(.+?)\s+(?:and then|and|then|aur|फिर|और)\s+(?:message|type|write|say|मैसेज|लिखो)(?: karo| करो)?[:, ]+(.+)$""")
    fun chatInstruction(input: String, pkg: String): MessageOrder? {
        val match = chat.matchEntire(clean(input)) ?: return null
        val app = when (pkg) {
            "com.facebook.orca", "com.facebook.mlite" -> "messenger"
            "com.whatsapp", "com.whatsapp.w4b" -> "whatsapp"
            "com.instagram.android", "com.instagram.lite" -> "instagram"
            "org.telegram.messenger" -> "telegram"
            else -> return null
        }
        return SmartTaskPilot.buildMessageOrder(app, match.groupValues[1], match.groupValues[2].trim('"'))
            ?.copy(candidatePackages = listOf(pkg))
    }

    internal fun stripEmojisAndDecorations(raw: String): String =
        raw.replace(Regex("""[\p{So}\p{Cn}\uFE0F\u200D]"""), " ")
            .replace(Regex("""[^\S\n]+"""), " ")
            .replace(Regex(""" *\n *"""), "\n")
            .trim()

    private val messagingApps = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "com.facebook.orca", "com.facebook.mlite",
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
        "com.instagram.android", "com.instagram.lite", "org.telegram.messenger", "org.telegram.messenger.web"
    )
    fun isMessagingPackage(pkg: String) = pkg in messagingApps

    private val sharedDestination = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:communit(?:y|ies)|groups?|channels?|broadcasts?|announcements?|members?|participants?|followers?|subscribers?|समुदाय|ग्रुप|सदस्य|चैनल|कम्युनिटी|समूह)(?![\p{L}\p{N}])"""
    )
    private val chatControl = Regex("""(?i)(?:messages?|chats?|inbox|dm|direct|messenger|send message|मैसेज|संदेश|चैट)""")
    internal fun isChatControl(query: String) = chatControl.matches(query.trim())
    internal fun shared(node: UiNodeSnapshot): Boolean =
        sharedDestination.containsMatchIn(node.viewIdResourceName.substringAfterLast('/') + " " + node.label + " " + node.hint)

    private val separators = Regex("""\s*(?:[·•|,\n]| - )\s*""")
    private val statusSuffix = Regex("""(?i)(?:active(?: now| \d+ ?[mhd] ago)?|online|offline|last seen .+|typing[.…]*|सक्रिय|ऑनलाइन)""")

    private val phoneFormat = Regex("""^\+?[0-9][0-9 ()-]{5,24}[0-9]$""")
    private fun normalizedPhone(value: String): String? {
        val trimmed = value.trim()
        if (!phoneFormat.matches(trimmed)) return null
        val digits = trimmed.filter { it.isDigit() || it == '+' }
        return digits.takeIf { Regex("""^\+?[0-9]{7,15}$""").matches(it) }
    }

    internal fun headerMatchesRecipient(label: String, recipient: String): Boolean {
        val r = stripEmojisAndDecorations(recipient).trim().lowercase()
        val raw = stripEmojisAndDecorations(label).lowercase()
        if (r.isEmpty() || raw.isEmpty() || sharedDestination.containsMatchIn(raw)) return false
        val rPhone = normalizedPhone(r)
        if (raw == r || (rPhone != null && normalizedPhone(raw) == rPhone)) return true
        val parts = raw.split(separators, limit = 2)
        if (parts.size != 2 || !statusSuffix.matches(parts.last())) return false
        val head = parts.first()
        return head == r || (rPhone != null && normalizedPhone(head) == rPhone)
    }

    private fun onScreen(tree: UiTreeSnapshot, n: UiNodeSnapshot): Boolean =
        !n.password && n.leftPx >= 0 && n.topPx >= 0 && n.rightPx <= tree.screenWidth &&
            n.bottomPx <= tree.screenHeight && n.rightPx > n.leftPx && n.bottomPx > n.topPx

    private fun distinctRows(nodes: List<UiNodeSnapshot>): List<UiNodeSnapshot> {
        val rows = ArrayList<UiNodeSnapshot>()
        for (n in nodes.sortedByDescending { it.clickable }) {
            // Merge nested accessibility wrappers only. Adjacent rows may share a name.
            if (rows.none { other ->
                    n.leftPx < other.rightPx && n.rightPx > other.leftPx &&
                        n.centerY >= other.topPx && n.centerY <= other.bottomPx &&
                        other.centerY >= n.topPx && other.centerY <= n.bottomPx
                }) rows.add(n)
        }
        return rows
    }

    internal fun recipientRows(tree: UiTreeSnapshot, name: String, minTop: Float): List<UiNodeSnapshot> {
        if (!isMessagingPackage(tree.foregroundPackage) || name.isBlank()) return emptyList()
        val sharedMarkers = tree.nodes.filter { onScreen(tree, it) && shared(it) }
        return distinctRows(tree.nodes.filter { n ->
            if (!onScreen(tree, n) || n.editable || n.scrollable || n.topPx < tree.screenHeight * minTop ||
                n.bottomPx > tree.screenHeight * .94f || n.bottomPx - n.topPx > tree.screenHeight * .22f ||
                shared(n)) return@filter false
            val id = n.viewIdResourceName.substringAfterLast('/')
            if (id.contains("message_text") || id.contains("snippet") || id.contains("preview")) return@filter false
            val primary = n.label.substringBefore('\n')
            (headerMatchesRecipient(primary, name) || (n.clickable && headerMatchesRecipient(n.label, name))) &&
                sharedMarkers.none { marker -> marker.centerY >= n.topPx && marker.centerY <= n.bottomPx ||
                    n.centerY >= marker.topPx && n.centerY <= marker.bottomPx }
        })
    }

    fun recipient(tree: UiTreeSnapshot, name: String, minTop: Float): UiNodeSnapshot? =
        recipientRows(tree, name, minTop).singleOrNull()

    internal fun verifiedComposer(tree: UiTreeSnapshot, pkg: String, recipient: String): UiNodeSnapshot? {
        if (tree.foregroundPackage != pkg || !isMessagingPackage(pkg)) return null
        val header = tree.nodes.filter {
            onScreen(tree, it) && !it.editable && it.topPx < tree.screenHeight * .20f &&
                it.bottomPx <= tree.screenHeight * .29f
        }
        if (header.any(::shared) || distinctRows(header.filter { headerMatchesRecipient(it.label, recipient) }).size != 1)
            return null
        return tree.nodes.singleOrNull {
            it.editable && onScreen(tree, it) && it.topPx > tree.screenHeight * .35f &&
                !it.viewIdResourceName.contains("search", true) && !it.hint.contains("search", true)
        }
    }

    internal fun visibleChatMessages(tree:UiTreeSnapshot, name:String): List<String> {
        if (tree.foregroundPackage !in setOf("com.whatsapp","com.facebook.orca","com.facebook.mlite") || name.isBlank()) return emptyList()
        val visible=tree.nodes.filter { !it.password && it.topPx>=0 && it.bottomPx<=tree.screenHeight &&
            it.leftPx>=0 && it.rightPx<=tree.screenWidth && it.label.isNotBlank() }
        val header=visible.singleOrNull { !it.editable && it.topPx < tree.screenHeight*.20f &&
            headerMatchesRecipient(it.label, name) } ?: return emptyList()
        val composer = verifiedComposer(tree, tree.foregroundPackage, name)
            ?: return emptyList()
        return visible.filter { !it.editable && it.topPx>=header.bottomPx && it.bottomPx<=composer.topPx &&
            it.viewIdResourceName.substringAfterLast('/') in setOf("message_text","message_body","message_text_view","message_content_text") }
            .sortedBy { it.topPx }.takeLast(6).map { it.label.trim() }
    }

    fun visibleNumber(tree: UiTreeSnapshot): String {
        val mobile = Regex("""(?<!\d)\+?\d[\d ()-]{5,20}\d(?!\d)""")
        val values = tree.nodes.filterNot { it.password || it.editable }.flatMap { n ->
            mobile.findAll(n.label).map { it.value }.filter { it.count(Char::isDigit) in 7..15 }.toList()
        }.distinctBy { it.filter(Char::isDigit) }
        return when (values.size) {
            0 -> "No phone number is visible. Open the contact details and ask again."
            1 -> "The number visible on screen is ${values.first()}."
            else -> "I see ${values.size} numbers. Open the contact you mean."
        }
    }
}
