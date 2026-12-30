package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.service.McpState
import ai.skydive.agent.voice.StandaloneTools
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

internal object InstagramVoice {
    enum class Action { REELS, MESSAGES, PROFILE, AUTO }
    fun instagram(pkg: String) = pkg == "com.instagram.android" || pkg == "com.instagram.lite"
    private val reel = Regex("""reels?|reals?|रील्स?|रील|रिल|रियल|रील्ज़""")
    private val message = Regex("""messages?|dms?|inbox|direct messages?|मैसेज|मैसेजेस|मेसेज|संदेश""")
    private val auto = Regex("""(?:turn on |start |enable |चालू करो )?(?:reels? |रील्स )?(?:auto ?scroll(?:ing)?|ऑटो ?स्क्रॉल|ऑटो स्क्रोल)(?: mode| मोड)?(?: on| ऑन| चालू| शुरू| start)?(?: kar do| karo| कर दो| करो| करदो)?""")
    private val prefix = Regex("""^(?:please |प्लीज |प्लीज़ )?(?:open|click|tap|select|press|go to|ओपन|क्लिक|टैप)(?: on)? (?:the )?""")
    private val suffix = Regex(""" (?:pe |par |पर |पे |को |ko )?(?:click|tap|open|खोल|खोलो|क्लिक|टैप|ओपन)(?: kar do| karo| kar| कर दो| करो| कर| दो| करदो)?$""")
    private val noun = Regex(""" (?:button|option|tab|icon|बटन|ऑप्शन|टैब|आइकन)$""")
    // Mixed-script ASR can put a postposition both before and after the word "button".
    private val connector = Regex(""" (?:pe|par|ke|ka|wale|wala|पे|पर|वाले|वाला|के|का)$""")
    fun parse(input: String, pkg: String): Action? {
        if (!instagram(pkg)) return null
        val text = ScreenCommands.clean(input).lowercase().replace("auto-scroll", "auto scroll").replace(Regex("""[,.!?।\s]+"""), " ").trim()
            .removePrefix("instagram ").removePrefix("इंस्टाग्राम ").removeSuffix(" please")
        if (auto.matches(text.replace("स्क्रोल","स्क्रॉल").replace("ऑटो scroll","auto scroll").replace("auto स्क्रॉल","auto scroll").replace("कर देना","कर दो").removeSuffix(" please"))) return Action.AUTO
        if (text in setOf("चलो रील्स","चलो रील","chalo reels","reels kholo","reels chalao","रील्स चलाओ","रील चलाओ","रील्स खोलो","रील्स में चलो","रील्स पर चलो")) return Action.REELS
        val direct = text.removePrefix("chalo ").removePrefix("चलो ").removePrefix("आपने ").removePrefix("आप ").removePrefix("अभी ").removePrefix("please ")
            .removeSuffix(" हम रील देखने वाले हैं").removeSuffix(" हम रील्स देखने वाले हैं").removeSuffix(" जल्दी").removeSuffix(" jaldi")
        val target = direct.replaceFirst(prefix, "").replace(suffix, "").removePrefix("instagram ").removePrefix("इंस्टाग्राम ")
            .removeSuffix(" on instagram").removeSuffix(" in instagram").replace(noun, "").replace(connector, "")
        if (target == text || text.contains(" मत ") || text.contains(" नहीं ") || text.contains(" mat ") || text.contains(" nahi ")) return null
        return when {
            reel.matches(target) || target in setOf("read","रीड") && (noun.containsMatchIn(text.replace(suffix,"")) || text.contains("click") || text.contains("क्लिक")) -> Action.REELS
            target in setOf("profile","my profile","your profile","प्रोफाइल","प्रोफ़ाइल","मेरी प्रोफाइल","मेरी प्रोफ़ाइल") -> Action.PROFILE
            message.matches(target) -> Action.MESSAGES
            else -> null
        }
    }

    private val reelIds = setOf("clips_tab","reels_tab","reel_tab","tab_reels","tab_clips","clips_tab_button","clips_tab_icon","reels_tab_button","reel_tab_button","tab_bar_reels","tab_clips_button","clips_icon")
    private val inboxIds = setOf("direct_tab","direct_inbox_tab","direct_inbox_button","action_bar_inbox_button","action_bar_direct_button","messages_tab","tab_direct","inbox_tab","direct_button")
    private val inboxLabel = Regex("""(?:instagram direct|direct|messenger|inbox|direct messages?|messages?|मैसेज|संदेश)(?:[, .\-()]+(?:tab|button|selected|not selected|new|unseen|\d+ of \d+|\d+\+? (?:new |unread )?(?:messages?|notifications?|requests?)))*""")
    private val reelLabel = Regex("""(?:reels?|clips|रील्स|रील)(?:[, .\-()]+(?:tab|button|selected|not selected|new|unseen|\d+ new|\d+ of \d+|double tap.*))*""")
    private val profileLabels = Regex("""(?:profile|my profile|your profile|follow|following|follow back|avatar|प्रोफ़ाइल|प्रोफाइल|फ़ॉलो|फॉलो)(?:[, ]+.*)?""")
    private val followers = Regex("""(?:^|[ ,])(?:followers|फ़ॉलोअर्स|फॉलोअर्स)(?:$|[ ,])""")
    private val following = Regex("""(?:^|[ ,])(?:following|फ़ॉलोइंग|फॉलोइंग)(?:$|[ ,])""")
    private val posts = Regex("""(?:^|[ ,])(?:posts|पोस्ट)(?:$|[ ,])""")
    private fun profileControl(n: UiNodeSnapshot): Boolean {
        val id = n.viewIdResourceName.substringAfterLast('/').lowercase()
        return id.contains("profile") || id.contains("avatar") || id.contains("follow") ||
            profileLabels.matches(n.label.trim().lowercase()) || profileLabels.matches(n.hint.trim().lowercase())
    }

    fun isProfile(tree: UiTreeSnapshot): Boolean {
        if (!instagram(tree.foregroundPackage)) return false
        val header = tree.nodes.filter { !it.password && !it.editable && it.centerY <= tree.screenHeight * .43f }
        return listOf(followers,following,posts).all { pattern ->
            header.any { pattern.containsMatchIn(it.label.trim().lowercase().replace('\n',' ')) }
        }
    }

    // Only retreat through a labelled Instagram Back button, never a generic swipe or guessed point.
    fun profileBack(tree: UiTreeSnapshot): UiNodeSnapshot? {
        if (!isProfile(tree) || tree.nodes.any { it.password || it.editable && it.focused }) return null
        return tree.nodes.singleOrNull { n ->
            n.clickable && !n.editable && !n.scrollable && !profileControl(n) &&
                n.centerX in 0f..(tree.screenWidth * .25f) && n.centerY in 0f..(tree.screenHeight * .16f) &&
                n.rightPx - n.leftPx in 12..(tree.screenWidth * .25f).toInt() &&
                n.bottomPx - n.topPx in 12..(tree.screenHeight * .14f).toInt() &&
                n.label.substringBefore(',').trim().lowercase() in setOf("back","navigate up","go back","वापस","पीछे")
        }
    }

    fun tab(tree: UiTreeSnapshot, action: Action): UiNodeSnapshot? {
        if (!instagram(tree.foregroundPackage) || tree.nodes.any { it.password || it.editable && it.focused }) return null
        fun contains(parent: UiNodeSnapshot, child: UiNodeSnapshot) =
            parent.leftPx <= child.leftPx && parent.rightPx >= child.rightPx &&
                parent.topPx <= child.topPx && parent.bottomPx >= child.bottomPx
        val inbox = action == Action.MESSAGES
        fun eligible(n: UiNodeSnapshot) = !n.editable && !n.scrollable && !n.password &&
            n.centerX in 0f..<tree.screenWidth.toFloat() && n.centerY in 0f..<tree.screenHeight.toFloat() &&
            n.rightPx - n.leftPx in 12..(tree.screenWidth * .36f).toInt() &&
            n.bottomPx - n.topPx in 12..(tree.screenHeight * .14f).toInt()
        // A labelled leaf may handle touch directly without ACTION_CLICK.
        // Never substitute its coordinates for a conflicting clickable wrapper.
        fun touchLeaf(n:UiNodeSnapshot): UiNodeSnapshot? = n.takeIf {
            !it.clickable && it.centerY >= tree.screenHeight*.76f &&
            (it.viewIdResourceName.substringAfterLast('/').lowercase() in reelIds + inboxIds +
                setOf("profile_tab","tab_profile","profile_tab_button","profile_tab_icon","profile_tab_avatar") ||
                tree.nodes.any { sibling -> sibling.clickable && eligible(sibling) &&
                    sibling.centerY >= tree.screenHeight*.76f && sibling.label.lowercase() in setOf("home","search","profile","reels") &&
                    kotlin.math.abs(sibling.centerX-it.centerX) > tree.screenWidth*.12f }) &&
            tree.nodes.none { other -> other !== n && !other.scrollable &&
                (other.clickable || other.editable || other.password) &&
                it.centerX >= other.leftPx && it.centerX <= other.rightPx &&
                it.centerY >= other.topPx && it.centerY <= other.bottomPx }
        }
        if (action == Action.PROFILE) {
            val ids = setOf("profile_tab","tab_profile","profile_tab_button","profile_tab_icon","profile_tab_avatar")
            val label = Regex("""(?:profile|my profile|your profile|प्रोफ़ाइल|प्रोफाइल)(?:[, ]+(?:tab|button|selected|not selected|[0-9]+ of [0-9]+))*""")
            fun matches(n:UiNodeSnapshot) = label.matches(n.label.trim().lowercase()) ||
                n.label.isBlank() && n.viewIdResourceName.substringAfterLast('/') in ids
            return tree.nodes.filter { eligible(it) && it.centerY>=tree.screenHeight*.76f && matches(it) }
                .mapNotNull { icon -> if (icon.clickable) icon else tree.nodes.singleOrNull { parent ->
                    eligible(parent) && parent.clickable && contains(parent,icon) &&
                        (parent.label.isBlank() || matches(parent))
                } ?: touchLeaf(icon) }.filter { button -> tree.nodes.none { other ->
                    eligible(other) && (contains(button,other) || contains(other,button)) &&
                        (other.viewIdResourceName.substringAfterLast('/') in reelIds + inboxIds ||
                            reelLabel.matches(other.label.lowercase()) || inboxLabel.matches(other.label.lowercase()))
                } }.distinct().singleOrNull()
        }
        val candidates = tree.nodes.filter(::eligible).mapNotNull { n ->
            val id = n.viewIdResourceName.substringAfterLast('/').lowercase()
            val known = id in (if (inbox) inboxIds else reelIds)
            val label = n.label.lowercase().trim()
            val bottom = n.centerY >= tree.screenHeight * .76f
            val top = inbox && n.centerY < tree.screenHeight * .16f && n.centerX > tree.screenWidth * .6f
            if (!bottom && !top || profileControl(n) || id.contains("share") || id.contains("send") ||
                id in (if (inbox) reelIds else inboxIds)) return@mapNotNull null
            val targetLabelPattern = if (inbox) inboxLabel else reelLabel
            val named = targetLabelPattern.matches(label)
            if (!named && !(known && (label.isBlank() || label == id))) return@mapNotNull null
            if (inbox && !known && label == "message" && !top && tree.nodes.none { it.clickable && it.centerY >= tree.screenHeight*.76f && reelLabel.matches(it.label.lowercase()) }) return@mapNotNull null
            val button = if (n.clickable) n else tree.nodes.singleOrNull { p ->
                val pId = p.viewIdResourceName.substringAfterLast('/').lowercase()
                val pLabel = p.label.trim().lowercase()
                eligible(p) && p.clickable && !profileControl(p) &&
                    !pId.contains("share") && !pId.contains("send") &&
                    pId !in (if (inbox) reelIds else inboxIds) &&
                    p.leftPx <= n.leftPx && p.rightPx >= n.rightPx &&
                    p.topPx <= n.topPx && p.bottomPx >= n.bottomPx &&
                    (pLabel.isBlank() || pLabel.equals(label, true) || targetLabelPattern.matches(pLabel))
            } ?: touchLeaf(n) ?: return@mapNotNull null
            // An icon inside a profile wrapper is never a Reels destination, even if
            // a stale accessibility child still advertises the old Reels resource ID.
            if (tree.nodes.any { other ->
                !other.password && profileControl(other) && other.rightPx - other.leftPx < tree.screenWidth * .42f &&
                    (contains(button,other) || contains(other,button))
            }) return@mapNotNull null
            button to known
        }
        return candidates.filter { it.second }.ifEmpty { candidates }.map { it.first }.distinct().singleOrNull()
    }

    suspend fun run(action: Action, pkg: String, active: () -> Boolean): String {
        val svc = SkydiveAccessibilityService.instance ?: return "Enable Android Accessibility for Screen Control."
        fun valid() = active() && !StandaloneTools.blocked() && McpState.mode.value == AgentMode.ACT &&
            SkydiveAccessibilityService.foregroundPackage() == pkg && !JarvisPolicy.asleep(svc) && !JarvisPolicy.protected(svc,pkg)
        if (!AutomationSettings.isEnabled(svc, AutomationFeature.SCREEN_CONTROL)) return "Enable Screen Control in Automation Studio."
        if (!valid()) return "Screen Control needs Act mode with Instagram open."
        val initial = runCatching { svc.captureUiTree(220) }.getOrNull() ?: return "Screen unavailable."
        if (!valid() || initial.foregroundPackage != pkg) return "Stopped."
        var current = initial
        if (action != Action.PROFILE && isProfile(initial) && tab(initial, action) == null) {
            val back = profileBack(initial) ?: return "This profile has no verified navigation button."
            if (!valid() || !svc.tapSnapshot(initial, back).ok) return "I couldn't leave the profile."
            for (attempt in 1..12) {
                delay(65)
                if (!valid()) return "Stopped."
                current = runCatching { svc.captureUiTree(220) }.getOrNull() ?: return "Screen unavailable."
                if (current.foregroundPackage != pkg || !valid()) return "Stopped."
                if (!isProfile(current) && (tab(current, action) != null ||
                    action != Action.MESSAGES && svc.viewerVisible(current))) break
            }
            if (isProfile(current)) return "The profile is still open."
        }
        if (action == Action.AUTO) {
            if (svc.watchingReels(pkg)) return "Auto-scroll is already on."
            val result = svc.toggleReelsAutoScroll(true, "current", true)
            if (result["ok"]?.jsonPrimitive?.booleanOrNull != true)
                return result["detail"]?.jsonPrimitive?.contentOrNull ?: "Check Reels automation in Automation Studio."
            repeat(38) {
                if (!valid() || !McpState.reelsAutoScrollRunning.value) return "Auto-scroll stopped."
                if (svc.watchingReels(pkg)) return "Reel auto-scroll is on."
                delay(75)
            }
            return "I couldn't verify the Reels player."
        }
        if (action == Action.MESSAGES || action == Action.PROFILE) PlaybackControl.stopNow()
        val title = if (action == Action.REELS) "Reels" else if (action == Action.PROFILE) "Profile" else "Messages"
        repeat(3) {
            if (!valid()) return "Stopped."
            val tree = if (it == 0) current else runCatching { svc.captureUiTree(220) }.getOrNull() ?: return "Screen unavailable."
            if (tree.foregroundPackage != pkg || !valid()) return "Stopped."
            val hit = tab(tree, action)
            if (if (action == Action.REELS) !isProfile(tree) && svc.viewerVisible(tree) else hit?.selected == true) return "$title is open."
            if (tree.nodes.any { it.password || it.editable && it.focused }) return "Close the editor first."
            if (hit != null) {
                if (!valid()) return "Stopped."
                val result = if (hit.clickable) svc.tapSnapshot(tree,hit) else {
                    val latest = svc.captureUiTree(220,updateActionCache=false)
                    val same = tab(latest,action)
                    if (!valid() || latest.foregroundPackage != pkg || same?.copy(id=hit.id) != hit) return@repeat
                    svc.tapPointVerified(hit.centerX,hit.centerY,title,latest.epochId)
                }
                if (result.ok) {
                    repeat(8) {
                        delay(85)
                        if (!valid()) return "Stopped."
                        val next = runCatching { svc.captureUiTree(180, updateActionCache = false) }.getOrNull() ?: return "Screen unavailable."
                        if (next.foregroundPackage != pkg) return "Stopped."
                        if (action == Action.PROFILE && tab(next,action)?.selected == true ||
                            action == Action.MESSAGES && tab(next, action)?.selected == true ||
                            action == Action.REELS && !isProfile(next) && svc.viewerVisible(next) ||
                            action == Action.MESSAGES && next.nodes.any { n ->
                                n.viewIdResourceName.substringAfterLast('/') in setOf("direct_inbox","inbox_recycler_view","direct_inbox_recycler_view","direct_inbox_search") ||
                                    n.label.lowercase() in setOf("message requests","requests","new message") && n.centerY < next.screenHeight * .42f
                            }) return "$title is open."
                    }
                    return "I couldn't verify that $title opened."
                }
                if (result.method !in setOf("changed_target","stale_target","stale_chat","stale_epoch")) return result.detail
            }
            if (action == Action.REELS && !isProfile(tree) && valid()) {
                val unified = svc.executeUnifiedTap(
                    query = "reels",
                    kind = ai.skydive.agent.screen.ScreenTargetResolver.TargetKind.NAVIGATION_TAB,
                    zoneHint = "bottom",
                    allowVisualOcr = true,
                    stillAllowed = ::valid,
                    verifyPostcondition = { _, after, _ ->
                        val okReels = after.elements.any { it.selected && (it.shortResourceId.contains("clips") || it.effectiveLabel.contains("reel", true)) } ||
                            svc.viewerVisible(runCatching { svc.captureUiTree(140, updateActionCache = false) }.getOrNull() ?: tree)
                        ai.skydive.agent.screen.ActionVerifier.VerificationResult(
                            if (okReels) ai.skydive.agent.screen.ActionPhase.SUCCESS else ai.skydive.agent.screen.ActionPhase.VERIFYING,
                            okReels,
                            if (okReels) "reels_verified" else "waiting_reels"
                        )
                    }
                )
                if (unified.ok) {
                    repeat(6) {
                        delay(70)
                        if (!valid()) return "Stopped."
                        val next = runCatching { svc.captureUiTree(180, updateActionCache = false) }.getOrNull() ?: return "Screen unavailable."
                        if (next.foregroundPackage != pkg) return "Stopped."
                        if (!isProfile(next) && svc.viewerVisible(next)) return "Reels is open."
                    }
                    return unified.detail
                }
            }
            delay(70)
        }
        return "I couldn't identify the $title tab on this screen."
    }
}
