package ai.skydive.agent.capabilities

import ai.skydive.agent.automation.PlaybackControl

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import java.util.Locale

data class InstantIntentMatch(
    val kind: String,
    val target: String,
    val label: String
)

data class InstantIntentResult(
    val handled: Boolean,
    val match: InstantIntentMatch? = null,
    val spokenFeedback: String = ""
)

object InstantIntentRouter {

    private val APP_PACKAGES: Map<String, Pair<String, String>> = linkedMapOf(
        "instagram lite" to ("com.instagram.lite" to "Instagram Lite"),
        "insta lite" to ("com.instagram.lite" to "Instagram Lite"),
        "whatsapp business" to ("com.whatsapp.w4b" to "WhatsApp Business"),
        "youtube music" to ("com.google.android.apps.youtube.music" to "YouTube Music"),
        "facebook lite" to ("com.facebook.lite" to "Facebook Lite"),
        "whatsapp" to ("com.whatsapp" to "WhatsApp"),
        "chrome" to ("com.android.chrome" to "Chrome"),
        "instagram" to ("com.instagram.android" to "Instagram"),
        "insta" to ("com.instagram.android" to "Instagram"),
        "tiktok" to ("com.zhiliaoapp.musically" to "TikTok"),
        "facebook" to ("com.facebook.katana" to "Facebook"),
        "messenger" to ("com.facebook.orca" to "Messenger"),
        "telegram" to ("org.telegram.messenger" to "Telegram"),
        "spotify" to ("com.spotify.music" to "Spotify"),
        "twitter" to ("com.twitter.android" to "X")
    )

    private val OPEN_VERBS = listOf(
        "open ", "launch ", "start ", "play music", "play song", "play songs",
        "kholo", "khol do", "khol dena", "chalu karo", "bajao", "lagao", "खोलो", "खोल दो", "बजाओ"
    )

    private val YOUTUBE_PLAY_PREFIXES = listOf(
        "search on youtube for ", "search on youtube ", "search youtube for ", "search youtube ",
        "youtube pe search karo ", "youtube par search karo ", "youtube pe ", "youtube par ",
        "play on youtube ", "play "
    )

    private val NEGATION_OR_META_REGEX = Regex(
        "(?i)\\b(don'?t|do\\s+not|never|should\\s+i|can\\s+i|how\\s+to|how\\s+do|why\\s+does|mat\\s+kholo|nahi\\s+kholna|nahi\\s+chahiye)\\b|मत\\s*खोलो|नहीं\\s*खोलना"
    )

    private val REEL_SCROLL_REGEX = Regex(
        "(?i)\\b(reel|reels|short|shorts)\\b"
    )

    private val AUTO_SCROLL_WORDS = listOf(
        "auto scroll", "autoscroll", "scroll up", "scroll automatically", "next reel",
        "reel over", "over and", "finish", "khatam", "अपने आप स्क्रॉल", "ऑटो स्क्रॉल"
    )

    private val COMMAND_PUNCTUATION = Regex("[.?!।,]+$")
    private val QUERY_PUNCTUATION = Regex("[.?!।]+$")
    private val YOUTUBE_SUFFIX = Regex("(?i)\\bon\\s+youtube\\b")
    private val QUERY_VERBS = Regex("(?i)\\b(kholo|chalao|lagao|bajao|play|search)\\b")
    private val APP_PREFIX = Regex("(?i)^(open|launch|start|kholo|khol do|chalu karo)\\s+")
    private val APP_SUFFIX = Regex("(?i)\\s+(kholo|khol do|chalu karo)$")
    private val NON_YOUTUBE_APPS = listOf(
        "instagram", "insta", "tiktok", "spotify", "whatsapp", "facebook", "telegram"
    )
    private val GENERIC_PLAY = setOf("it", "music", "song", "songs", "pause", "next", "again", "video", "reel", "reels")
    // Preserve specific-before-generic matching without compiling patterns per utterance.
    private val appMatchers = APP_PACKAGES.map { (name, pkg) ->
        Regex("\\b${Regex.escape(name)}\\b") to pkg
    }

    private val recentLaunchLock = Any()
    @Volatile private var lastLaunchedKey: String = ""
    @Volatile private var lastLaunchedAtMs: Long = 0L

    fun wasRecentlyLaunched(kind: String, target: String, windowMs: Long = 3_500L): Boolean {
        val key = "${kind.lowercase(Locale.US)}|${target.trim().lowercase(Locale.US)}"
        val now = System.currentTimeMillis()
        synchronized(recentLaunchLock) {
            return key == lastLaunchedKey && (now - lastLaunchedAtMs) < windowMs
        }
    }

    fun markLaunched(kind: String, target: String) {
        val key = "${kind.lowercase(Locale.US)}|${target.trim().lowercase(Locale.US)}"
        synchronized(recentLaunchLock) {
            lastLaunchedKey = key
            lastLaunchedAtMs = System.currentTimeMillis()
        }
    }

    internal fun resetRecentLaunchForTest() {
        synchronized(recentLaunchLock) {
            lastLaunchedKey = ""
            lastLaunchedAtMs = 0L
        }
    }

    fun parseAction(command: String): InstantIntentMatch? {
        val raw = command.trim()
        if (raw.isEmpty()) return null
        if (NEGATION_OR_META_REGEX.containsMatchIn(raw)) return null

        val lower = raw.lowercase(Locale.US)
            .replace(COMMAND_PUNCTUATION, "")
            .trim()

        if (PlaybackControl.requestedReels(lower)) {
            val target = PlaybackControl.target(lower)
            if (target == "current" && !PlaybackControl.explicitVideo(lower)) {
                val front = PlaybackControl.reelApp(SkydiveAccessibilityService.foregroundPackage())
                    ?: return InstantIntentMatch("auto_scroll_start","down","Auto-scroll")
                return InstantIntentMatch("reels_autoscroll",front,"Wait for playback end")
            }
            return InstantIntentMatch("reels_autoscroll",target,"Wait for playback end")
        }
        if (PlaybackControl.stopPhrase(lower) && lower !in setOf("stop reels","stop scrolling","stop auto scrolling") &&
            (lower.contains("scroll") || lower.contains("स्क्रॉल"))) {
            return InstantIntentMatch("auto_scroll_stop","down","Stop scrolling")
        }
        if (Regex("""(?i)\b(?:mat|nahi|off|roko|band|reply|message|type|write|explain)\b|बंद|मत |नहीं|भेज|लिख""").containsMatchIn(lower) &&
            (lower.contains("scroll") || lower.contains("स्क्रॉल"))) return null
        if (lower in listOf("stop reels", "stop scrolling", "stop auto scrolling") &&
            (lower == "stop reels" || ai.skydive.agent.service.McpState.reelsAutoScrollRunning.value))
            return InstantIntentMatch("reels_autoscroll_stop", "instagram", "Stop scrolling")
        val page = Regex("""(?:(?:mujhe|sidhe|seedhe|open|show|go to|take me to|deepdive) +)*(accessibility|overlay|app info|notification access|settings?)(?: +(?:settings?|kholo|par leke jao|pe le jao|open karo))*""")
            .matchEntire(lower)?.groupValues?.get(1)
        if (page != null) return InstantIntentMatch("settings_page", page.replace(' ', '_').let { if (it == "setting") "settings" else it }, page)

        val looksLikeQuestionAboutApp = lower.contains("kya chal raha") ||
            lower.contains("kya dikh raha") ||
            lower.contains("kya hai") ||
            lower.contains("what's on") ||
            lower.contains("whats on") ||
            lower.contains("analyze") ||
            lower.contains("analyse")
        if (looksLikeQuestionAboutApp) return null

        // 0A. Continuous auto-scroll / next & previous reel / skip ad intents
        if (lower in setOf("stop scrolling", "stop auto scroll", "stop autoscroll", "scroll band karo", "स्क्रॉल बंद करो")) {
            return InstantIntentMatch("auto_scroll_stop", "down", "Stop Auto-Scroll")
        }
        if (lower.startsWith("auto scroll") || lower.startsWith("autoscroll") || lower.startsWith("start auto scroll") || lower.startsWith("keep scrolling")) {
            val dir = when {
                lower.contains("up") -> "up"
                lower.contains("left") -> "left"
                lower.contains("right") -> "right"
                else -> "down"
            }
            return InstantIntentMatch("auto_scroll_start", dir, "Auto-Scroll ($dir)")
        }
        if (lower in setOf("next reel", "next short", "skip reel", "अगली रील")) {
            return InstantIntentMatch("reel_step", "next", "Next Reel")
        }
        if (lower in setOf("previous reel", "prev reel", "last reel", "पिछली रील")) {
            return InstantIntentMatch("reel_step", "prev", "Previous Reel")
        }
        if (lower in setOf("skip ad", "skip the ad", "skip ads", "ad skip karo", "ऐड स्किप करो")) {
            return InstantIntentMatch("skip_ad", "manual", "Skip Ad")
        }

        // 0. Reels / Shorts auto-scroll intent requires explicit scroll/stop intent (never hijack "click reel button on Instagram"!)
        val hasReelsScrollIntent = AUTO_SCROLL_WORDS.any { lower.contains(it) } ||
            lower.contains("stop auto") || lower.contains("stop scroll") || lower.contains("band karo")
        if (REEL_SCROLL_REGEX.containsMatchIn(lower) && hasReelsScrollIntent) {
            val appTarget = when {
                lower.contains("instagram lite") || lower.contains("insta lite") -> "instagram lite"
                lower.contains("instagram") || lower.contains("insta") -> "instagram"
                lower.contains("tiktok") -> "tiktok"
                lower.contains("youtube") -> "youtube"
                else -> "instagram"
            }
            val stopScroll = lower.contains("stop auto") || lower.contains("stop scroll") || lower.contains("band karo")
            return InstantIntentMatch(
                kind = if (stopScroll) "reels_autoscroll_stop" else "reels_autoscroll",
                target = appTarget,
                label = if (stopScroll) "Stop Reels Auto-Scroll" else "Reels Auto-Scroll ($appTarget)"
            )
        }

        // Do not hijack click/tap/press/compound commands into a bare OS app launch!
        val isUiActionOrCompound = Regex(
            "(?i)\\b(click|lick|tap|press|hit|scroll|swipe|type|write|capture|take\\s+photo|take\\s+picture|selfie|message|send|dm|then|aur)\\b|\\band\\b"
        ).containsMatchIn(lower)
        if (isUiActionOrCompound) {
            // Still allow explicit single YouTube search phrases without compound actions
            val onlyYtSearch = !Regex("(?i)\\b(click|lick|tap|press|hit|scroll|swipe|capture|take\\s+photo|message|send|dm|reel|reels)\\b")
                .containsMatchIn(lower) && !lower.contains(" and ") && !lower.contains(" then ")
            if (!onlyYtSearch) return null
        }

        // 1. Check YouTube search / play ONLY when NOT targeting another social/music app
        val mentionsNonYouTubeApp = NON_YOUTUBE_APPS.any { lower.contains(it) }

        if (!mentionsNonYouTubeApp) {
            for (prefix in YOUTUBE_PLAY_PREFIXES) {
                val idx = lower.indexOf(prefix)
                if (idx >= 0) {
                    val trailing = raw.substring(idx + prefix.length)
                        .replace(YOUTUBE_SUFFIX, "")
                        .replace(QUERY_VERBS, "")
                        .replace(QUERY_PUNCTUATION, "")
                        .trim()
                    val looksLikeGenericPlay = prefix == "play " && (
                        trailing.isEmpty() ||
                            trailing.lowercase(Locale.US) in GENERIC_PLAY
                        )
                    val isYouTubeScoped = prefix.contains("youtube") || lower.contains("youtube") ||
                        (prefix == "play " && !looksLikeGenericPlay && !REEL_SCROLL_REGEX.containsMatchIn(trailing))
                    if (isYouTubeScoped && trailing.isNotBlank() && !looksLikeGenericPlay) {
                        return InstantIntentMatch(
                            kind = "youtube_search",
                            target = trailing,
                            label = "YouTube: $trailing"
                        )
                    }
                }
            }
        }

        val hasOpenIntent = OPEN_VERBS.any { lower.contains(it) } ||
            lower == "youtube" || lower == "whatsapp" || lower == "chrome" ||
            lower == "instagram" || lower == "instagram lite" || lower == "spotify" ||
            lower == "camera" || lower == "settings" || lower == "music"
        if (!hasOpenIntent) return null

        if (lower.contains("music") || lower.contains("gana") || lower.contains("gaana") ||
            lower.contains("song") || lower.contains("songs") || lower.contains("संगीत") || lower.contains("गाना")
        ) {
            return if (lower.contains("youtube music")) {
                InstantIntentMatch("app", "com.google.android.apps.youtube.music", "YouTube Music")
            } else {
                InstantIntentMatch("music", Intent.CATEGORY_APP_MUSIC, "Music")
            }
        }

        if (lower.contains("youtube") || lower.contains("यूट्यूब")) {
            return if (lower.contains("youtube music")) {
                InstantIntentMatch("app", "com.google.android.apps.youtube.music", "YouTube Music")
            } else {
                InstantIntentMatch("youtube_home", "vnd.youtube://", "YouTube")
            }
        }

        if (lower.contains("camera") || lower.contains("कैमरा")) {
            return InstantIntentMatch("camera", MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, "Camera")
        }
        if (lower.contains("settings") || lower.contains("सेटिंग")) {
            return InstantIntentMatch("settings", Settings.ACTION_SETTINGS, "Settings")
        }

        for ((regex, pkgAndLabel) in appMatchers) {
            if (regex.containsMatchIn(lower)) {
                return InstantIntentMatch("app", pkgAndLabel.first, pkgAndLabel.second)
            }
        }

        return null
    }

    fun execute(context: Context, command: String): InstantIntentResult {
        if (NEGATION_OR_META_REGEX.containsMatchIn(command)) return InstantIntentResult(handled = false)
        val match = parseAction(command) ?: run {
            val dynamicPkg = resolveInstalledAppByQuery(context, command) ?: return InstantIntentResult(handled = false)
            InstantIntentMatch("app", dynamicPkg.first, dynamicPkg.second)
        }
        val ok = dispatch(context, match)
        return if (ok) {
            markLaunched(match.kind, match.target)
            InstantIntentResult(handled = true, match = match, spokenFeedback = "")
        } else {
            InstantIntentResult(handled = false, match = match)
        }
    }

    private fun resolveInstalledAppByQuery(context: Context, rawCommand: String): Pair<String, String>? {
        val cleaned = rawCommand.trim()
            .replace(APP_PREFIX, "")
            .replace(APP_SUFFIX, "")
            .trim()
            .lowercase(Locale.US)
        if (cleaned.length < 2) return null
        return runCatching {
            val pm = context.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(mainIntent, 0)
            var best: Pair<String, String>? = null
            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                val label = ri.loadLabel(pm).toString().trim()
                if (label.isEmpty()) continue
                val lowLabel = label.lowercase(Locale.US)
                if (lowLabel == cleaned) return pkg to label
                if (best == null && (lowLabel.contains(cleaned) || cleaned.contains(lowLabel))) {
                    best = pkg to label
                }
            }
            best
        }.getOrNull()
    }

    fun openYouTubeSearch(context: Context, query: String): Boolean {
        val clean = query.trim()
        if (clean.isEmpty()) return false
        val encoded = Uri.encode(clean)
        val url = "https://www.youtube.com/results?search_query=$encoded"
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.google.android.youtube")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            ai.skydive.agent.voice.LaunchAudioProtection.arm()
            context.startActivity(intent)
            true
        }.getOrElse {
            runCatching {
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(webIntent)
                true
            }.getOrDefault(false)
        }
    }

    fun dispatch(context: Context, match: InstantIntentMatch): Boolean = when (match.kind) {
        "settings_page" -> SystemSettingsHub.openSystemPanel(context, match.target).ok
        "auto_scroll_start" -> {
            if (!AutomationSettings.isEnabled(context, AutomationFeature.AUTO_SCROLL)) {
                false
            } else {
                SkydiveAccessibilityService.instance?.toggleAutoScroll(enable = true, direction = match.target)?.get("running")?.toString() == "true"
            }
        }
        "auto_scroll_stop" -> {
            ai.skydive.agent.automation.PlaybackControl.stopNow()
            true
        }
        "reel_step" -> {
            if (!AutomationSettings.isEnabled(context, AutomationFeature.REELS_AUTOMATION)) {
                false
            } else {
                SkydiveAccessibilityService.instance?.stepReel(match.target)?.ok == true
            }
        }
        "skip_ad" -> {
            if (!AutomationSettings.isEnabled(context, AutomationFeature.SCREEN_CONTROL)) {
                false
            } else {
                SkydiveAccessibilityService.instance?.trySkipVisibleAd(forceManual = true)?.ok == true
            }
        }
        "reels_autoscroll" -> {
            val svc = SkydiveAccessibilityService.instance
            if (svc != null && AutomationSettings.isEnabled(context, AutomationFeature.REELS_AUTOMATION)) {
                val front = PlaybackControl.reelApp(SkydiveAccessibilityService.foregroundPackage())
                val app = if (match.target != "current") match.target else front.orEmpty()
                app.isNotEmpty() && svc.toggleReelsAutoScroll(enable = true, appName = app, autoLoop = true)["running"]?.toString() == "true"
            } else false
        }
        "reels_autoscroll_stop" -> {
            ai.skydive.agent.automation.PlaybackControl.stopNow()
            true
        }
        "music" -> openDefaultMusicApp(context)
        "youtube_home" -> openYouTubeHome(context)
        "youtube_search" -> openYouTubeSearch(context, match.target)
        "camera" -> runCatching {
            val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        "settings" -> runCatching {
            val intent = Intent(Settings.ACTION_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        "app" -> openApp(context, match.target)
        else -> false
    }

    private fun openDefaultMusicApp(context: Context): Boolean {
        val musicIntent = runCatching {
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            }
        }.getOrNull()
        if (musicIntent != null && runCatching { context.startActivity(musicIntent); true }.getOrDefault(false)) {
            return true
        }
        for (pkg in listOf("com.spotify.music", "com.google.android.apps.youtube.music", "com.sec.android.app.music", "com.miui.player", "com.google.android.youtube")) {
            val launch = runCatching { context.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
            if (launch != null) {
                launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                if (runCatching { context.startActivity(launch); true }.getOrDefault(false)) return true
            }
        }
        return openYouTubeHome(context)
    }

    fun openYouTubeHome(context: Context): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube://")).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        ai.skydive.agent.voice.LaunchAudioProtection.arm()
        context.startActivity(intent)
        true
    }.getOrElse {
        runCatching {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(webIntent)
            true
        }.getOrDefault(false)
    }

    private fun openApp(context: Context, packageName: String): Boolean = runCatching {
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage(packageName) ?: return false
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        ai.skydive.agent.voice.LaunchAudioProtection.arm()
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
