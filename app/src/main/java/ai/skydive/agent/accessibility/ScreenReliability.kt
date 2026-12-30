package ai.skydive.agent.accessibility

/** A single stale read may be renewed only on the same window and control. */
internal data class ScreenStamp(val epoch:Long, val takeover:Long, val pkg:String, val window:Int) {
    fun canRenew(oldEpoch:Long, live:ScreenStamp):Boolean =
        epoch==oldEpoch && live.epoch==epoch+1 && takeover==live.takeover &&
            pkg.isNotBlank() && pkg==live.pkg && window>=0 && window==live.window
}

internal object ScreenReliability {
    fun appWindow(pkg:String, own:String):Boolean = pkg.isNotBlank() && pkg!=own &&
        pkg!="ai.skydive.agent" && pkg!="com.android.systemui" && pkg!="android" &&
        !pkg.contains("inputmethod",true) && !pkg.contains("permissioncontroller",true)

    fun freshMatch(old:UiNodeSnapshot, nodes:List<UiNodeSnapshot>):UiNodeSnapshot? {
        if (!old.clickable || old.password || old.editable || old.scrollable ||
            old.label.isBlank() && old.viewIdResourceName.isBlank()) return null
        return nodes.singleOrNull { it.copy(id=old.id)==old }
    }

    fun safeNavigation(label:String, resource:String):Boolean {
        val base = label.lowercase().substringBefore('\n').substringBefore(',').trim()
            .replace(Regex("""\s+[0-9०-९,]+(?:\s*(?:items?|files?))?$"""), "").trim()
        return base in setOf(
            "reels","reel","रील्स","profile","my profile","your profile","प्रोफ़ाइल","प्रोफाइल",
            "messages","inbox","direct messages","मैसेज","search","settings","about",
            "home","explore","library","subscriptions","notifications","chats","calls","updates","status",
            "documents","document","डॉक्यूमेंट","डॉक्यूमेंट्स","photos","videos","audio","music",
            "downloads","download","archives","apks","apps","all files","sd card"
        ) || resource.substringAfterLast('/') in setOf(
            "clips_tab","reels_tab","profile_tab","direct_tab","tab_reels","tab_profile"
        )
    }
}

/** A timer is a last resort only while the verified player provides no progress signal. */
internal class ReelFallback {
    private var since:Long? = null
    fun reset() { since=null }
    fun due(now:Long, hasProgress:Boolean, paused:Boolean):Boolean {
        if (hasProgress || paused) { reset(); return false }
        val start = since ?: now.also { since=it }
        if (now-start<13_000L) return false
        reset()
        return true
    }
}
