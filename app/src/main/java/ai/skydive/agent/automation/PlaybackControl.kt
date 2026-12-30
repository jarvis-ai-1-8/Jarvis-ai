package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.service.McpState

object PlaybackControl {
    private val clockPair = Regex("""(?i)(?:(?:playback|video|seek|time)(?: progress| position)?[: ,]+)?(\d{1,3}):([0-5]\d)\s*(?:/|of|out of|में से|का)\s*(\d{1,3}):([0-5]\d)""")
    data class PlayerClock(val position: Int, val total: Int) {
        val percent get() = 100f * position / total
    }
    fun clockPercent(text:String):Float = playerClock(text)?.percent ?: -1f
    fun playerClock(text:String):PlayerClock? {
        val fields=clockPair.matchEntire(text.trim())?.groupValues ?: return null
        val position=fields[1].toInt()*60+fields[2].toInt()
        val total=fields[3].toInt()*60+fields[4].toInt()
        return if (total>0 && position<=total) PlayerClock(position, total) else null
    }
    private val percentage=Regex("""(?i)(?:progress[: ,]+)?([0-9]{1,3}(?:[.][0-9]+)?)\s*(?:%|percent|प्रतिशत)""")
    fun namedProgress(label:String):Float = percentage.matchEntire(label.trim())?.groupValues?.get(1)
        ?.toFloatOrNull()?.takeIf { it in 0f..100f } ?: -1f

    // Extrapolate from Android's monotonic PLAYING position only within this media item.
    // A stale session that outlives its duration cannot trigger a second swipe.
    fun sessionPercent(position:Long,duration:Long,updated:Long,now:Long,speed:Float):Float {
        if (duration !in 1L..3600000L || position !in 0L..duration || updated <= 0 || updated>now ||
            !speed.isFinite() || speed <= 0f || speed>4f) return -1f
        val played=position+(now-updated)*speed.toDouble()
        if (played > duration+500) return -1f
        return (played*100.0/duration).coerceAtMost(100.0).toFloat()
    }

    internal fun remainingMs(position: Long, duration: Long, updated: Long, now: Long, speed: Float): Long? {
        if (sessionPercent(position, duration, updated, now, speed) < 0f) return null
        return kotlin.math.ceil((duration - position) / speed.toDouble() - (now - updated)).toLong().coerceAtLeast(0L)
    }

    fun reelApp(pkg:String):String? = when(pkg) {
        "com.google.android.youtube" -> "youtube"
        "com.instagram.lite" -> "instagram lite"
        "com.instagram.android" -> "instagram"
        "com.facebook.lite" -> "facebook lite"
        "com.facebook.katana" -> "facebook"
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill" -> "tiktok"
        else -> null
    }

    private val auto = Regex("""(?:\bauto[ -]?(?:scroll(?:ing)?|(?:reels?|release) scroll(?:ing)?)\b|ऑटो[ -]?स्क्रॉल(?:िंग)?|अपने आप स्क्रॉल|scroll automatically)""")
    private val shortVideo = Regex("""\b(?:reels?|release|shorts?|insta(?:gram)?|tik ?tok|facebook)\b|रील|शॉर्ट्स|इंस्टाग्राम|फेसबुक|टिकटॉक""")
    private val unrelated = Regex("""\b(?:send|message|type|write|reply|text|explain|why|never|mat|nahi|stop|pause|cancel|band|roko|off)\b|don't|do not|बंद|रोक|मत |नहीं|भेज|लिख""")
    private val everySeconds = Regex("""(?i)(?:every|har|हर)\s+(\d{1,2})\s*(?:sec(?:ond)?s?|s\b|सेकंड|सेकेंड)""")
    fun intervalSeconds(text: String): Int? =
        everySeconds.find(clean(text))?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(4, 60)
    fun explicitVideo(text:String) = shortVideo.containsMatchIn(clean(text)) || endMode(text)
    fun requestedReels(text:String):Boolean {
        val s = clean(text)
        if (unrelated.containsMatchIn(s)) return false
        return endMode(s) || (intervalSeconds(s) != null && s.contains("scroll") || (intervalSeconds(s) != null && shortVideo.containsMatchIn(s))) ||
            (auto.containsMatchIn(s) && (shortVideo.containsMatchIn(s) ||
            s.matches(Regex("""(?:(?:start|enable|turn on) )?(?:auto[ -]?scroll(?:ing)?|ऑटो[ -]?स्क्रॉल(?:िंग)?)(?: (?:par |pe |पर )?(?:set |सेट )?(?:kar do|karo|कर दो|करो|चालू करो|on|please))?"""))))
    }
    fun target(text:String):String {
        val s=clean(text)
        val lite=s.contains("lite") || s.contains("लाइट")
        return when {
            s.contains("facebook") || s.contains("फेसबुक") -> if(lite) "facebook lite" else "facebook"
            s.contains("tik tok") || s.contains("tiktok") || s.contains("टिकटॉक") -> "tiktok"
            s.contains("insta") || s.contains("इंस्टाग्राम") -> if(lite) "instagram lite" else "instagram"
            s.contains("youtube") || s.contains("shorts") || s.contains("यूट्यूब") || s.contains("शॉर्ट्स") -> "youtube"
            else -> "current"
        }
    }
    private fun clean(s:String) = s.lowercase().replace(Regex("""[,.!?।\s]+""")," ").trim()
        .replaceFirst(Regex("""^(?:hey )?(?:jarvis|जार्विस) """),"").removePrefix("please ")
    private val stop = Regex("""(?:(?:stop|pause|cancel|halt)(?: (?:the )?(?:auto ?scroll(?:ing)?|scroll(?:ing)?|reels?|shorts?|now|it|please))?|(?:stop ){1,2}stop|(?:auto ?scroll(?:ing)?|scroll(?:ing)?|reels?|स्क्रॉल(?:िंग)?|रील्स?) (?:stop|रोको|रोक दो|बंद करो|बंद कर दो|band kar do|band karo|roko)|स्टॉप|स्टाप|रुको|रुक जाओ|रोको|रोक दो|बस करो|ruko|roko|ruk jao|bas karo)""")
    private val stopAuto = Regex("""(?:(?:stop|pause|cancel|रोको|बंद करो) )?(?:(?:instagram|youtube|facebook|tiktok|इंस्टाग्राम) )?(?:(?:reels?|shorts?|रील्स?) )?(?:ऑटो[ -]?स्क्रॉल(?:िंग)?|auto[ -]?scroll(?:ing)?)(?: (?:ko |को )?(?:stop(?: kar do)?|roko|band kar do|band karo|off|बंद करो|बंद कर दो|रोक दो|रोको|स्टॉप))""")
    private val stopFirst = Regex("""(?:stop|pause|cancel|रोको|बंद करो|स्टॉप) (?:the )?(?:(?:instagram|youtube|facebook|tiktok|इंस्टाग्राम) )?(?:(?:reels?|shorts?|रील्स?) )?(?:ऑटो[ -]?स्क्रॉल(?:िंग)?|auto[ -]?scroll(?:ing)?)(?: (?:reels?|shorts?|now|please))?""")
    fun stopPhrase(text:String) = clean(text).let { stop.matches(it) || stopAuto.matches(it) || stopFirst.matches(it) ||
        it in setOf("stop reel scrolling","stop scrolling reels","स्टॉप ऑटो स्क्रॉल","ऑटो स्क्रॉल मत करो","बस रुक जाओ") }
    @Volatile private var stoppedAt = 0L
    fun justStopped() = stoppedAt != 0L && System.nanoTime()-stoppedAt in 0L..1800000000L
    fun stopNow() {
        if (McpState.autoScrollRunning.value || McpState.reelsAutoScrollRunning.value) stoppedAt=System.nanoTime()
        SkydiveAccessibilityService.instance?.stopScrolling()
        McpState.clearCursor()
    }
    fun endMode(text:String):Boolean {
        val s=clean(text)
        if (unrelated.containsMatchIn(s)) return false
        return Regex("""reels?|shorts?|रील|शॉर्ट|video|वीडियो""").containsMatchIn(s) &&
            Regex("""finish|ends?\b|complete|over\b|khatam|khatm|खत्म|ख़त्म|पूरी""").containsMatchIn(s) &&
            Regex("""scroll|swipe|next|advance|स्क्रॉल|अगल|दूसर|agli|dusri""").containsMatchIn(s) &&
            !Regex("""don't|do not|never|मत |नहीं|nahi""").containsMatchIn(s)
    }
    fun closeVideo(text:String):Boolean = clean(text) in setOf("close the floating player","close the floating youtube video","floating video ko band kar do","इस वीडियो को बंद कर दो","फ्लोटिंग वीडियो को बंद कर दो","इस फ्लोटिंग वीडियो को बंद कर दो","close the youtube mini player","close the mini player","यूट्यूब का वीडियो बंद कर दो","close picture in picture","close the pip window") || Regex("""(?:(?:close|dismiss|quit|stop) (?:this |the |my )?(?:youtube|यूट्यूब|यू ट्यूब|floating|mini|pip|picture in picture|youtube floating|youtube mini)? ?(?:video|player|window|वीडियो)?|(?:इस |ये |यह |इसको |is |ye |yeh |this )?(?:(?:youtube|यूट्यूब|यू ट्यूब|फ्लोटिंग|floating|mini|pip|youtube floating|youtube mini) )?(?:(?:video|वीडियो|player|window|प्लेयर) )?(?:को |ko )?(?:बंद कर दो|बंद करो|हटा दो|band kar do|band karo|close kar do))""").matches(clean(text)) &&
        Regex("""youtube|यूट्यूब|यू ट्यूब|floating|फ्लोटिंग|mini|pip|picture in picture|video|वीडियो|इसको|player""").containsMatchIn(clean(text))
}

/** One swipe per observed playback cycle. Missing progress is never completion. */
internal class ReelEndDetector {
    private var last = -1f
    private var advances = 0
    private var waitingForReset = false
    private var clockTotal = 0
    private var lastSecond = -1
    private var secondAdvances = 0
    private var secondSince = 0L

    // Whole-second counters often never display the duration itself before replay.
    fun observeClock(clock: PlaybackControl.PlayerClock, now: Long): Boolean {
        if (clock.total != clockTotal) {
            reset()
            clockTotal = clock.total
        }
        val second = clock.position
        if (waitingForReset) {
            if (second != 0) return false
            waitingForReset = false
            lastSecond = 0
            secondSince = now
            secondAdvances = 0
            return false
        }
        if (second == lastSecond) return false
        val wrap = now - secondSince >= 300L && second == 0 && lastSecond == clock.total - 1 &&
            secondAdvances >= minOf(2, clock.total - 1) && clock.total >= 2
        if (second == lastSecond + 1 && lastSecond >= 0) secondAdvances++ else secondAdvances = 0
        lastSecond = second
        secondSince = now
        if (wrap || second == clock.total && secondAdvances >= minOf(2, clock.total)) {
            waitingForReset = true
            return true
        }
        return false
    }
    fun reset() {
        clockTotal = 0
        lastSecond = -1
        secondAdvances = 0
        last = -1f
        advances = 0
        waitingForReset = false
    }

    // Only a real, advancing player range qualifies. Line and elapsed-time clocks
    // retain their own exact completion / replay rules.
    fun nearRangeEnd():Boolean = advances >= 2 && last in 94f..100f && !waitingForReset

    fun observe(percent: Float): Boolean {
        if (!percent.isFinite() || percent !in 0f..100f) return false
        if (waitingForReset) {
            if (percent <= 30f) {
                reset()
                last = percent
            }
            return false
        }
        val previous = last
        last = percent
        if (previous < 0f || percent == previous) return false
        // Cross the real endpoint or observe a near-end loop. Never use a near-end
        // percentage alone: even the last five percent may contain several seconds.
        if (percent < previous) {
            val loop = advances >= 1 && previous >= 95f && percent <= 12f
            advances = 0
            waitingForReset = loop
            return loop
        }
        // Sparse player clocks can jump over half a short clip. A jump alone never
        // completes playback. Require another advance or a confirmed wrap.
        if (percent - previous > 40f) { advances = 1; return false }
        advances++
        if (percent < 100f || advances < 2) return false
        waitingForReset = true
        advances = 0
        return true
    }
}
