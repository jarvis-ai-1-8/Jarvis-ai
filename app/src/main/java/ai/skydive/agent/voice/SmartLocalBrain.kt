package ai.skydive.agent.voice

import ai.skydive.agent.automation.ScreenCommands
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.agent.MediaAndFileHub
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.capabilities.ContactsAndCommsHub
import ai.skydive.agent.capabilities.MacroHub
import ai.skydive.agent.capabilities.SystemSettingsHub
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.brain.JarvisContextMemory
import ai.skydive.agent.control.ExecutionControlGate
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.SkydiveNotificationService
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class ReflexResult(
    val handled: Boolean,
    val reply: String,
    val actionSummary: String,
    val shouldPauseVoiceLoop: Boolean = false,
    val isOfflineNotice: Boolean = false,
    val fastSpeech: Boolean = true
)

/**
 * Shared <80 ms, $0 bilingual (Hindi + Hinglish + English) on-device reflex engine for BOTH
 * Voice Mode and Direct Chat.
 */
object SmartLocalBrain {

    private val replyCounter = AtomicInteger(0)
    @Volatile private var cachedLauncherLabels: Map<String, String> = emptyMap()
    @Volatile private var cachedLauncherAtMs: Long = 0L

    // Exact agent emergency stop phrases — scoped so "stop music", "pause music",
    // "stop skipping ads", "Chrome band karo", or "torch band karo" NEVER get hijacked!
    private val EXACT_STOP_PHRASES = setOf(
        "stop", "pause", "cancel", "halt", "quiet", "silence", "enough",
        "stop now", "stop please", "stop it", "stop this",
        "stop jarvis-ai", "stop jarvis ai", "stop skydive", "stop deep dive", "stop deepdive", "stop jarvis", "stop agent", "stop assistant",
        "stop explanation", "stop explaining", "stop talking", "stop speaking",
        "stop reading", "stop voice", "stop answer", "stop summary",
        "close explanation", "close dossier", "close briefing", "close card", "close hud",
        "pause jarvis-ai", "pause jarvis ai", "pause skydive", "pause deep dive", "pause deepdive", "pause jarvis", "pause agent", "be quiet", "shut up",
        "रुको", "रुक जाओ", "रोको", "बंद करो", "चुप", "चुप रहो", "चुप हो जाओ",
        "समझाना बंद करो", "बोलना बंद करो", "बस करो",
        "ruko", "ruk jao", "bas karo", "chup", "chup raho", "chup ho jao",
        "samjhana band karo", "bolna band karo",
        "jarvis-ai band karo", "jarvis ai band karo", "jarvis-ai ruko", "skydive band karo", "deep dive band karo", "deepdive band karo", "jarvis band karo", "skydive ruko", "deep dive ruko", "deepdive ruko", "jarvis ruko"
    )

    private val STOP_PREFIXES = listOf(
        "stop explain", "stop explal", "stop explin", "stop talk",
        "stop speak", "stop read", "stop narrat", "stop brief"
    )

    private val RESUME_KEYWORDS = listOf(
        "resume", "continue", "unpause", "resume jarvis-ai", "resume jarvis ai", "resume skydive", "resume jarvis", "resume deepdive",
        "शुरू करो", "आगे बढ़ो", "जारी रखो", "shuru karo", "chalu karo"
    )

    fun isResumePhrase(raw: String): Boolean {
        val norm = normalize(raw).trimEnd('.', '?', '!', '।').trim()
        return norm in RESUME_KEYWORDS || norm == "act mode" || norm == "एक्ट मोड"
    }

    private val GREETING_EXACT = setOf(
        "hi", "hey", "hello", "hii", "hiii", "yo", "namaste", "namaskar",
        "good morning", "good afternoon", "good evening",
        "नमस्ते", "नमस्कार", "हेलो", "हाय", "सुप्रभात", "शुभ संध्या",
        "hi jarvis-ai", "hello jarvis-ai", "hey jarvis-ai", "jarvis-ai", "jarvis ai", "hi skydive", "hello skydive", "hey skydive", "hey jarvis", "hi jarvis", "hello jarvis", "jarvis"
    )

    /**
     * Ultra-fast (<10ms) composed, polite personal-assistant replies so Jarvis responds immediately
     * with a calm, professional tone.
     */
    fun tryInstantSmallTalk(context: Context, rawText: String): ReflexResult? {
        val raw = rawText.trim()
        ai.skydive.agent.core.JarvisIdentity.reply(context, JarvisPlan.command(raw))?.let {
            return ReflexResult(true, it, "instant_identity", fastSpeech = true)
        }
        if (raw.isEmpty() || raw.length > 48) return null
        val norm = normalize(raw)
        val hi = containsDevanagari(raw)
        val name = runCatching { ai.skydive.agent.core.AgentPrefs.getUserName(context).trim() }.getOrDefault("")
        val greetName = if (name.isNotBlank()) " $name" else ""

        return when {
            norm in GREETING_EXACT -> {
                val reply = if (hi) pick("नमस्ते$greetName! बताइए, क्या करना है?", "जी$greetName, मैं सुन रहा हूँ। बोलिए।")
                else pick("Hey$greetName, I'm here. What's next?", "Hi$greetName! Ready whenever you are.")
                ReflexResult(true, reply, "instant_greeting", fastSpeech = true)
            }
            norm.contains("how are you") || norm.contains("how r u") || norm.contains("kaise ho") ||
                norm.contains("kya haal") || norm.contains("kya chal raha") || norm.contains("कैसे हो") ||
                norm.contains("क्या हाल") -> {
                val reply = if (hi) pick("मैं बिल्कुल ठीक हूँ$greetName। बताइए, आज क्या करना है?", "सब सुचारु चल रहा है$greetName। मैं आपकी क्या मदद करूँ?")
                else pick("Doing well, thanks$greetName. How about you?", "I'm good$greetName. How's your day going?")
                ReflexResult(true, reply, "instant_checkin", fastSpeech = true)
            }
            norm.contains("are you there") || norm.contains("are you listening") || norm.contains("can you hear me") ||
                norm.contains("sun rahe") || norm.contains("सुन रहे") || norm == "talk to me" -> {
                val reply = if (hi) "जी, मैं आपको साफ़ सुन पा रहा हूँ। कृपया आगे बोलिए।" else "Yes, I'm listening."
                ReflexResult(true, reply, "instant_presence", fastSpeech = true)
            }

            norm == "help" || norm.contains("what can you do") || norm.contains("kya kar sakte") ||
                norm.contains("क्या कर सकते") -> {
                val reply = if (hi) "आप कह सकते हैं: 'हनुमान चालीसा चलाओ', 'फोटो खींचकर वॉलपेपर लगाओ', 'स्क्रीन नीचे करो', या AntiGem के साथ इमेज बनवाएँ।"
                else "You can ask me to open apps, play music, capture a photo and set your wallpaper, draft emails, control volume and brightness, or generate images with AntiGem."
                ReflexResult(true, reply, "instant_help", fastSpeech = true)
            }
            THANKS_PATTERNS.any { norm == it || norm.startsWith("$it ") } -> {
                val reply = if (hi) "कोई बात नहीं$greetName। कोई और काम हो तो बताइए।" else "You are welcome$greetName. Let me know if you need anything else."
                ReflexResult(true, reply, "instant_thanks", fastSpeech = true)
            }
            norm == "bye" || norm == "goodbye" || norm == "see you" || norm == "good night" ||
                norm == "alvida" || norm == "अलविदा" -> {
                val reply = if (hi) "ठीक है$greetName। ज़रूरत पड़ने पर मुझे फिर से टैप कीजिए।" else "Understood$greetName. I will be here whenever you need me."
                ReflexResult(true, reply, "instant_bye", shouldPauseVoiceLoop = true, fastSpeech = true)
            }
            else -> null
        }
    }

    private val THANKS_PATTERNS = listOf(
        "thank you", "thanks", "thx", "shukriya", "dhanyawad", "dhanyavaad",
        "शुक्रिया", "धन्यवाद", "थैंक यू", "थैंक्स"
    )

    private val HINDI_APP_ALIASES = mapOf(
        "यूट्यूब" to "YouTube",
        "यू ट्यूब" to "YouTube",
        "youtube" to "YouTube",
        "व्हाट्सएप" to "WhatsApp",
        "व्हाट्सऐप" to "WhatsApp",
        "whatsapp" to "WhatsApp",
        "instagram lite" to "Instagram Lite",
        "insta lite" to "Instagram Lite",
        "इंस्टाग्राम लाइट" to "Instagram Lite",
        "इंस्टाग्राम" to "Instagram",
        "instagram" to "Instagram",
        "क्रोम" to "Chrome",
        "chrome" to "Chrome",
        "गैलरी" to "Gallery",
        "gallery" to "Gallery",
        "फ़ोटो" to "Photos",
        "फोटो" to "Photos",
        "photos" to "Photos",
        "कैमरा" to "Camera",
        "camera" to "Camera",
        "सेटिंग्स" to "Settings",
        "सेटिंग" to "Settings",
        "settings" to "Settings",
        "फ़ाइलें" to "Files",
        "फाइल" to "Files",
        "मैप्स" to "Maps",
        "maps" to "Maps",
        "टेलीग्राम" to "Telegram",
        "telegram" to "Telegram",
        "जीमेल" to "Gmail",
        "gmail" to "Gmail",
        "स्पॉटिफाई" to "Spotify",
        "spotify" to "Spotify",
        "फेसबुक" to "Facebook",
        "facebook" to "Facebook",
        "fb" to "Facebook",
        "ट्विटर" to "X",
        "twitter" to "X",
        "एक्स" to "X",
        "insta" to "Instagram",
        "yt" to "YouTube"
    )

    private val YT_SEARCH_HINGLISH = Regex(
        """^(?:youtube|यूट्यूब|यू\s*ट्यूब)\s+(?:pe|par|पर|mein|में)\s+(.+?)\s+(?:search\s+karo|search|सर्च\s+करो|चलाओ|play\s+karo|dikhao|दिखाओ)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val YT_SEARCH_EXPLICIT_EN = Regex(
        """^(?:search|find|play)\s+(?:(?:youtube|यूट्यूब)\s+for\s+(.+)|(.+?)\s+(?:on|in)\s+(?:youtube|यूट्यूब))[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val YT_OPEN_AND_SEARCH = Regex(
        """^(?:open|launch|go\s+to)\s+(?:youtube|यूट्यूब|यू\s*ट्यूब)[,\s]+(?:(?:and|then|aur|और)\s+)?(?:search(?:\s+for)?|find|look\s+up)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val YT_OPEN_AND_PLAY = Regex(
        """^(?:open|launch|go\s+to)\s+(?:youtube|yt|यूट्यूब|यू\s*ट्यूब)[,\s]+(?:(?:and|then|aur|और)\s+)?(?:play|listen\s+to)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val MUSIC_OPEN_AND_PLAY = Regex(
        """^(?:open|launch|go\s+to)\s+(music|spotify|youtube\s+music|yt\s+music|music\s+app|music\s+player|song|म्यूज़िक|म्यूजिक)[,\s]+(?:(?:and|then|aur|और)\s+)?(?:play|listen\s+to|search|find)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val MUSIC_OPEN_AND_PLAY_HI = Regex(
        """^(music|म्यूज़िक|म्यूजिक|spotify|youtube\s+music|yt\s+music)\s+(?:open\s+karke|khol\s*ke|खोलकर|खोल\s*के|kholo\s+aur|खोलो\s+और)\s+(.+?)\s+(?:play(?:\s+karo)?|चलाओ|बजाओ|सुनाओ|दिखाओ)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val PLAY_ON_APP_REGEX = Regex(
        """^(?:play|listen\s+to)\s+(.+?)\s+(?:on|in)\s+(music|spotify|youtube\s+music|yt\s+music|youtube|yt|म्यूज़िक|म्यूजिक|यूट्यूब)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_MEDIA_WORDS = setOf(
        "a song", "song", "songs", "some song", "some songs", "any song",
        "music", "some music", "a music", "any music", "something", "a video",
        "video", "videos", "gana", "gaana", "ek gana", "koi gana",
        "गाना", "एक गाना", "कोई गाना", "म्यूज़िक", "म्यूजिक", "वीडियो", "सॉन्ग"
    )
    private val YT_OPEN_AND_SEARCH_HI = Regex(
        """^(?:youtube|यूट्यूब)\s+(?:open\s+karke|khol\s*ke|खोलकर|खोल\s*के)\s+(.+?)\s+(?:search(?:\s+karo)?|सर्च\s*करो|ढूंढो|दिखाओ)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val WEB_SEARCH_REGEX = Regex(
        """^(?:(?:open|launch)\s+(?:chrome|google|browser)\s+(?:and|then)\s+(?:search(?:\s+for)?|find)\s+|google\s+|search\s+(?:google|web)\s+for\s+)(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val CALL_EN_REGEX = Regex(
        """^(?:please\s+)?(?:call|dial|phone|ring)\s+(?:to\s+)?(?:my\s+)?(.+?)(?:\s+please)?[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val CALL_HI_REGEX = Regex(
        """^(.+?)\s+(?:ko\s+call\s+karo|ko\s+phone\s+karo|को\s+कॉल\s+करो|को\s+फोन\s+करो|को\s+फ़ोन\s+करो)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val REMEMBER_ALIAS_REGEX = Regex(
        """^(?:remember|save)\s+(?:my\s+)?([a-zA-Z\u0900-\u097F]+)\s+(?:is|as|=)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val WHATSAPP_EN_REGEX = Regex(
        """^(?:whatsapp|message\s+on\s+whatsapp)\s+([a-zA-Z0-9+\u0900-\u097F_-]+)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val WHATSAPP_HI_REGEX = Regex(
        """^(.+?)\s+(?:ko|को)\s+(?:whatsapp|व्हाट्सएप|व्हाट्सऐप)\s+(?:pe|par|पर)\s+(.+?)\s+(?:bhejo|send\s+karo|भेजो|बोलो)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val BRIGHTNESS_REGEX = Regex(
        """^(?:(?:set|change|make|turn|put|adjust)\s+(?:the\s+|screen\s+)?)?(?:brightness|रोशनी|ब्राइटनेस)\s*(?:to|at|set|=|ko|को)?\s*(\d{1,3})\s*%?(?:\s*(?:karo|करो|set\s+karo))?[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val VOLUME_PERCENT_REGEX = Regex(
        """^(?:(?:set|change|make|turn|put|adjust)\s+(?:the\s+|media\s+)?)?(?:volume|आवाज़|आवाज|sound)\s+(?:to\s+|set\s+|at\s+|ko\s+|को\s+)?(\d{1,3})\s*%?(?:\s*(?:karo|करो|par|पर))?[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val TIMER_EN_REGEX = Regex(
        """^(?:set\s+(?:a\s+)?)?timer(?:\s+for)?\s+(\d+)\s*(sec|secs|second|seconds|min|mins|minute|minutes|hr|hrs|hour|hours)(?:\s+for\s+(.+?))?[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val TIMER_HI_REGEX = Regex(
        """^(\d+)\s*(सेकंड|मिनट|घंटे|second|minute|min)\s*(?:का|ka)?\s*(?:टाइमर|timer)(?:\s+लगाओ|\s+सेट\s+करो|\s+lagao|\s+set\s+karo)?[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val ALARM_EN_REGEX = Regex(
        """^(?:set\s+(?:an\s+)?alarm\s+(?:for|at)|wake\s+me\s+up\s+at)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?(?:\s+for\s+(.+?))?[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val PLAY_MUSIC_EN_REGEX = Regex(
        """^(?:play|listen\s+to)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val COPY_TEXT_REGEX = Regex(
        """^copy\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val DELETE_FILE_REGEX = Regex(
        """^(?:delete|trash|remove\s+file)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val ENGLISH_OPEN_REGEX = Regex(
        """^(?:open|launch|start)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val HINDI_SUFFIX_OPEN_REGEX = Regex(
        """^(.+?)\s+(?:खोलो|ओपन\s+करो|चालू\s+करो|kholo|open\s+karo)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val HINDI_PREFIX_OPEN_REGEX = Regex(
        """^(?:खोलो|ओपन\s+करो|kholo)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    fun isImmediateStopPhrase(utterance: String): Boolean {
        val norm = normalize(utterance).trimEnd('.', '?', '!', '।').trim()
        if (norm in EXACT_STOP_PHRASES) return true
        return STOP_PREFIXES.any { norm.startsWith(it) }
    }

    /**
     * Single source of truth for routing between <30ms SmartLocalBrain reflexes and the
     * streaming HybridJarvisBrain / AntiGem LLM. Simple app opens like "open Facebook" or
     * "open Twitter" stay on the instant local path, while genuine multi-step chains,
     * live news reads, and free-form chat route to the live brain.
     */
    fun shouldPreferHybridBrain(utterance: String): Boolean {
        val raw = utterance.trim()
        if (raw.isEmpty()) return false
        val norm = normalize(raw).trimEnd('.', '?', '!', '।').trim()

        if (norm in GREETING_EXACT || norm in setOf("kya haal hai", "how are you", "kaise ho")) {
            return true
        }
        // Direct YouTube / Google search deep links execute in <20ms locally without LLM wait.
        if (extractYouTubeQuery(raw) != null || WEB_SEARCH_REGEX.matches(raw)) {
            return false
        }
        // Simple single-app launches ("open Facebook", "open Twitter", "open X") stay instant!
        if (extractAppLaunchTarget(raw) != null) {
            return false
        }
        // Direct instant screen control ("scroll down", "go back", "tap Search", "show numbers", "screenshot", etc.)
        val directScreenPrefixes = listOf(
            "scroll ", "swipe ", "tap ", "click ", "press ", "go back", "go home",
            "recent app", "recents", "show number", "clear overlay", "clear screen",
            "clear hud", "take screenshot", "screenshot", "lock screen", "lock phone",
            "quick settings", "open notification", "zoom in", "zoom out", "webcam zoom",
            "camera zoom", "reset zoom"
        )
        if (directScreenPrefixes.any { norm.startsWith(it) || norm == it.trim() }) {
            return false
        }

        val multiStepMarkers = listOf(" and ", " then ", " aur ", " uske baad ", " और ")
        if (multiStepMarkers.any { norm.contains(it) }) return true

        val liveBrainMarkers = listOf(
            "latest news", "recent posts", "trending", "x.com/",
            "send message", "message ", "dm ", "tell me about",
            "summarize", "explain ", "what is ", "who is ", "why ",
            "brainstorm", "idea", "script", "story", "poem", "creative",
            "strategy", "roadmap", "plan ", "hook", "caption", "slogan",
            "write ", "draft ", "improve ", "rewrite ", "critique", "compare ",
            "roast", "joke", "pitch", "suggest", "recommend", "design ", "professional"
        )
        return liveBrainMarkers.any { norm.contains(it) } ||
            ai.skydive.agent.brain.IntelligenceDirector.classifyMode(raw) in setOf(
                ai.skydive.agent.brain.CognitiveMode.CREATIVE,
                ai.skydive.agent.brain.CognitiveMode.EXECUTIVE
            )
    }

    fun containsDevanagari(text: String): Boolean =
        text.any { ch -> ch in '\u0900'..'\u097F' }

    fun extractMusicPlayRequest(utterance: String): Pair<String, String?>? {
        val raw = utterance.trim()
        if (raw.isEmpty()) return null
        fun pkgFor(appToken: String): String? = when (appToken.trim().lowercase(Locale.US)) {
            "spotify" -> "com.spotify.music"
            "youtube music", "yt music" -> "com.google.android.apps.youtube.music"
            "youtube", "yt", "यूट्यूब" -> "com.google.android.youtube"
            else -> null
        }
        MUSIC_OPEN_AND_PLAY.matchEntire(raw)?.let { m ->
            val song = m.groupValues[2].trim().trimEnd('.', '?', '!', '।')
            if (song.isNotEmpty() && song.lowercase(Locale.US) !in GENERIC_MEDIA_WORDS) {
                return song to pkgFor(m.groupValues[1])
            }
        }
        MUSIC_OPEN_AND_PLAY_HI.matchEntire(raw)?.let { m ->
            val song = m.groupValues[2].trim().trimEnd('.', '?', '!', '।')
            if (song.isNotEmpty() && song.lowercase(Locale.US) !in GENERIC_MEDIA_WORDS) {
                return song to pkgFor(m.groupValues[1])
            }
        }
        PLAY_ON_APP_REGEX.matchEntire(raw)?.let { m ->
            val song = m.groupValues[1].trim().trimEnd('.', '?', '!', '।')
            if (song.isNotEmpty() && song.lowercase(Locale.US) !in GENERIC_MEDIA_WORDS) {
                return song to pkgFor(m.groupValues[2])
            }
        }
        return null
    }

    private val RUN_MEDIA_REGEX = Regex(
        """^(?:run|play|watch|stream|lagao|chalao)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val OPEN_ON_YT_COMPOUND_REGEX = Regex(
        """^(?:open|launch|run|play|watch)\s+(.+?)\s+(?:on|in)\s+(?:youtube|yt|यूट्यूब)(?:\s+.*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val HINDI_MEDIA_PLAY_REGEX = Regex(
        """^(.+?)\s+(?:chalao|chala\s+do|lagao|laga\s+do|dikhao|dekho|sunao|चलाओ|चला\s+दो|लगाओ|दिखाओ|देखो|सुनाओ)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val REMEMBER_FACT_REGEX = Regex(
        """^(?:(?:always\s+)?remember(?:\s+that)?|yaad\s+rakhna(?:\s+ki)?|याद\s+रखना(?:\s+कि)?)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )
    private val FORGET_FACT_REGEX = Regex(
        """^(?:forget(?:\s+about)?|bhool\s+jao|भूल\s+जाओ)\s+(.+?)[.?!।]*$""",
        RegexOption.IGNORE_CASE
    )

    private val NON_MEDIA_RUN_PREFIXES = setOf(
        "macro", "routine", "focus mode", "cinema mode", "night mode", "clean desk",
        "timer", "alarm", "command", "code", "script", "test"
    )

    /**
     * Cleans noisy/stuttered STT media queries into one sharp search query:
     * e.g. "Mahabharat Mahabharat any video on youtube" -> "Mahabharat"
     * e.g. "open Mahabharat on YouTube play Mahabharat any video" -> "Mahabharat"
     */
    fun cleanMediaQuery(raw: String): String {
        var s = AndroidTtsProvider.collapseStutteredWords(raw).trim()
        // Handle compound STT repeats like "open Mahabharat on YouTube play Mahabharat any video" -> "Mahabharat"
        val compoundDup = Regex("(?i)^(?:open|launch|play|watch)\\s+(.+?)\\s+(?:on|in)\\s+(?:youtube|yt|spotify)(?:\\s+and)?\\s+(?:play|open|watch|run|search)\\s+\\1\\b.*$").matchEntire(s)
        if (compoundDup != null) {
            s = compoundDup.groupValues[1]
        }
        // Strip trailing platform qualifiers and polite conversational tails ONLY (never corrupt real titles like "Play With Fire" or "La La Land"!)
        s = s.replace(Regex("(?i)\\s+(?:on|in)\\s+(?:youtube|yt|spotify|youtube\\s+music|yt\\s+music|music)(?:\\s+app)?\\s*[.?!।]*$"), "")
            .replace(Regex("(?i)^(?:youtube|yt)\\s+(?:pe|par|mein)\\s+"), "")
            .replace(Regex("(?i)\\s+(?:any|some|koi\\s*bhi)\\s+(?:video|videos|song|songs|episode|clip|gaana|gana)\\s*[.?!।]*$"), "")
            .replace(Regex("(?i)\\s+(?:please|plz|jarvis-ai|deep\\s*x|jarvis|skydive)\\s*[.?!।]*$"), "")
            .replace(Regex("(?i)\\s+(?:chalao|chala\\s+do|lagao|laga\\s+do|dikhao|play\\s+karo|search\\s+karo)\\s*[.?!।]*$"), "")
        // Strip at most ONE leading command verb ("play Play With Fire" -> "Play With Fire", "play La La Land" -> "La La Land"),
        // without stripping "Play" from titles starting with "Play With...", "Play Dead", or "Play Date"!
        s = s.replaceFirst(Regex("(?i)^(?:please\\s+)?(?:play|watch|listen\\s+to)\\s+(?!with\\b|dead\\b|date\\b|it\\s+cool\\b)"), "")
        // If a compound utterance repeated "play X" inside the captured group ("Mahabharat play Mahabharat"), strip the repeated command clause
        val dupClause = Regex("(?i)^(.+?)\\s+(?:play|open|watch|run|search)\\s+\\1\\b.*$").matchEntire(s)
        if (dupClause != null) {
            s = dupClause.groupValues[1]
        }
        return s.replace(Regex("\\s+"), " ").trim(' ', '.', '?', '!', '।', ',', '"', '\'')
    }

    fun extractYouTubeQuery(utterance: String): String? {
        val raw = AndroidTtsProvider.collapseStutteredWords(utterance.trim())
        if (raw.isEmpty()) return null
        if (Regex("(?i)\\b(instagram|insta|tiktok|reel|reels)\\b").containsMatchIn(raw)) return null
        YT_OPEN_AND_SEARCH.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()
            ?.let { cleanMediaQuery(it).ifBlank { it } }
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        YT_OPEN_AND_SEARCH_HI.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()
            ?.let { cleanMediaQuery(it).ifBlank { it } }
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        YT_SEARCH_HINGLISH.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()
            ?.let { cleanMediaQuery(it).ifBlank { it } }
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        val enMatch = YT_SEARCH_EXPLICIT_EN.matchEntire(raw)
        if (enMatch != null) {
            val q = enMatch.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: enMatch.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
            if (!q.isNullOrBlank()) {
                val cleaned = cleanMediaQuery(q).ifBlank { q.trim() }
                if (cleaned.lowercase(Locale.US) !in GENERIC_MEDIA_WORDS) return cleaned
            }
        }
        // Handles "open Mahabharat on YouTube play Mahabharat any video" -> "Mahabharat"
        OPEN_ON_YT_COMPOUND_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.let { first ->
            val cleaned = cleanMediaQuery(first)
            if (cleaned.length >= 2 && cleaned.lowercase(Locale.US) !in GENERIC_MEDIA_WORDS) return cleaned
        }
        YT_OPEN_AND_PLAY.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { target ->
                val cleaned = cleanMediaQuery(target)
                    .lowercase(Locale.US)
                    .removePrefix("the song ")
                    .removePrefix("song ")
                    .trim()
                if (cleaned.isNotEmpty() && cleaned !in GENERIC_MEDIA_WORDS) {
                    return cleanMediaQuery(target)
                }
            }
        if (JarvisContextMemory.extractOrdinalSelection(raw) != null) return null
        // Handles "run Mahabharat", "watch Mahabharat", "play Mahabharat any video"
        RUN_MEDIA_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.let { body ->
            val lowBody = body.trim().lowercase(Locale.US)
            val rawLow = raw.trim().lowercase(Locale.US)
            if (NON_MEDIA_RUN_PREFIXES.none { lowBody.startsWith(it) }) {
                val cleaned = cleanMediaQuery(body)
                if (cleaned.length >= 2 && cleaned.lowercase(Locale.US) !in GENERIC_MEDIA_WORDS &&
                    (lowBody.contains("video") || rawLow.startsWith("run ") || rawLow.startsWith("watch "))
                ) {
                    return cleaned
                }
            }
        }
        HINDI_MEDIA_PLAY_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.let { body ->
            val lowBody = body.trim().lowercase(Locale.US)
            if (listOf("torch", "flash", "light", "wifi", "bluetooth", "fan", "timer", "alarm", "music", "song", "gana", "गाना", "लाइट", "टॉर्च").none { lowBody.contains(it) }) {
                val cleaned = cleanMediaQuery(body)
                if (cleaned.length >= 2 && cleaned.lowercase(Locale.US) !in GENERIC_MEDIA_WORDS) return cleaned
            }
        }
        return null
    }

    fun extractAppLaunchTarget(utterance: String): String? {
        val raw = utterance.trim()
        if (raw.isEmpty()) return null
        val norm = normalize(raw)

        if (norm.contains(" and ") ||
            norm.contains(" then ") ||
            norm.contains(" aur ") ||
            raw.contains(" और ") ||
            norm.contains(" upload ") ||
            norm.contains(" search ")
        ) {
            return null
        }

        val candidate = ENGLISH_OPEN_REGEX.matchEntire(raw)?.groupValues?.get(1)?.trim()
            ?: HINDI_SUFFIX_OPEN_REGEX.matchEntire(raw)?.groupValues?.get(1)?.trim()
            ?: HINDI_PREFIX_OPEN_REGEX.matchEntire(raw)?.groupValues?.get(1)?.trim()
            ?: return null

        val cleaned = candidate.trim().trimEnd('.', '?', '!', '।')
        if (cleaned.isEmpty() || cleaned.length > 40) return null
        // Let dedicated panel/macro handlers claim "wifi settings", "battery settings", "cinema mode", etc.
        val low = cleaned.lowercase(Locale.US)
        if (low.endsWith(" settings") || low.endsWith(" panel") || low.endsWith(" mode")) return null
        return HINDI_APP_ALIASES[cleaned] ?: HINDI_APP_ALIASES[low] ?: cleaned
    }

    fun tryHandle(context: Context, backend: PhoneAgentBackend, utterance: String): ReflexResult? {
        val raw = utterance.trim()
        if (raw.isEmpty()) return null
        val norm = normalize(raw).trimEnd('.', '?', '!', '।').trim()
        val hi = containsDevanagari(raw)

        // 1. Instant Stop / Pause (strictly scoped to agent stop phrases)
        if (isImmediateStopPhrase(raw)) {
            backend.call("stop", JsonObject(emptyMap()))
            McpState.clearHoloDossier()
            val reply = if (hi) {
                pick("रोक दिया।", "ठीक है, रुक गया।")
            } else {
                pick("Stopped.", "Standing by.")
            }
            return ReflexResult(true, reply, "stop", shouldPauseVoiceLoop = false)
        }

        // 2. Resume / Mode Switches (also releases ExecutionControlGate takeover latch!)
        if (isResumePhrase(raw)) {
            ExecutionControlGate.resumeAfterUserConfirmation(userConfirmed = true, acknowledgeUnresolved = true)
            val res = backend.call("set_mode", buildJsonObject { put("mode", AgentMode.ACT.wireValue) })
            val reply = if (res.isError) {
                res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Couldn't switch mode right now."
            } else if (hi) {
                pick("दोबारा तैयार हूँ।", "एक्ट मोड चालू है, बताइए क्या करना है।")
            } else {
                pick("Back in action. What's next?", "Resumed. Go ahead.")
            }
            return ReflexResult(true, reply, "set_mode(act)")
        }

        if (norm == "guide mode" || norm == "guide only" || raw.contains("गाइड मोड")) {
            backend.call("set_mode", buildJsonObject { put("mode", AgentMode.GUIDE.wireValue) })
            val reply = if (hi) {
                "गाइड मोड चालू है — अब मैं सिर्फ़ हाईलाइट करके दिखाऊँगा।"
            } else {
                "Switched to Guide mode — I'll highlight without tapping."
            }
            return ReflexResult(true, reply, "set_mode(guide)")
        }

        // 2b. Saved & Built-in Macros / Routines ("focus mode", "cinema mode", "run night mode", etc.)
        tryHandleMacroTrigger(context, backend, raw, norm)?.let { return it }

        if (ScreenCommands.isNumber(raw)) {
            val svc = SkydiveAccessibilityService.instance
                ?: return ReflexResult(true, "Enable Screen Control first.", "screen_unavailable")
            if (norm.startsWith("open ")) {
                val app = norm.substringAfter("open ").substringBefore(" ")
                val result = backend.call("open_app", buildJsonObject { put("app", app) })
                val pkg = result.payload["package"]?.jsonPrimitive?.contentOrNull
                if (result.isError || pkg == null || !svc.awaitPackageReadyBlocking(pkg, 1800L))
                    return ReflexResult(true, "I couldn't verify that $app opened.", "launch_failed")
            }
            val tree = runCatching { svc.captureUiTree(120) }.getOrNull()
            val text = tree?.let(ScreenCommands::visibleNumber) ?: "This screen is private or unavailable."
            return ReflexResult(true, text, "visible_number", fastSpeech = true)
        }
        if (ScreenCommands.isReels(raw)) {
            val res = ai.skydive.agent.automation.SmartTaskPilot.executeInstantButtonClick(context, "reels")
            return ReflexResult(true, res.detail, "reels_tab", fastSpeech = true)
        }
        if (ScreenCommands.isSend(raw) || norm in setOf("bhej do", "bhejo", "भेज दो", "भेजें", "पठाऊ", "पठाउनुहोस्")) {
            if (McpState.mode.value != AgentMode.ACT) return ReflexResult(true, "Switch to Act mode to send.", "blocked")
            val res = SkydiveAccessibilityService.instance?.clickSendButtonReliable()
            return ReflexResult(true, res?.detail ?: "Enable Screen Control first.", "click_send_button", fastSpeech = true)
        }
        ai.skydive.agent.automation.VoiceNumbers.parse(norm)?.let { command ->
            val pkg = SkydiveAccessibilityService.foregroundPackage()
            val reply = ai.skydive.agent.automation.VoiceNumbers.run(command,backend) {
                !StandaloneTools.blocked() && McpState.mode.value == AgentMode.ACT &&
                    !ai.skydive.agent.core.JarvisPolicy.protected(context,pkg) &&
                    !ai.skydive.agent.core.JarvisPolicy.asleep(context) &&
                    ai.skydive.agent.core.AutomationSettings.isEnabled(context,ai.skydive.agent.core.AutomationFeature.SCREEN_CONTROL) &&
                    SkydiveAccessibilityService.foregroundPackage() == pkg
            }
            return ReflexResult(true, reply, "voice_numbers", fastSpeech = true)
        }
        if (ai.skydive.agent.automation.VoiceNavigation.cursorCommand(norm)) {
            val pkg = SkydiveAccessibilityService.foregroundPackage()
            val reply = ai.skydive.agent.overlay.ScreenMarker.tapHere(pkg) {
                !StandaloneTools.blocked() && McpState.mode.value == AgentMode.ACT && SkydiveAccessibilityService.foregroundPackage() == pkg
            }
            return ReflexResult(true, reply, "cursor_tap", fastSpeech = true)
        }
        if (norm in setOf("click that", "click it", "tap that")) {
            val point = McpState.highlight.value
            val svc = SkydiveAccessibilityService.instance
            if (point == null || point.kind == "ripple" || System.currentTimeMillis() - point.createdAtMs > 5000 ||
                svc == null || McpState.mode.value != AgentMode.ACT)
                return ReflexResult(true, "Which button? Say its name or ask me to show numbers.", "clarify_click")
            val tree = runCatching { svc.captureUiTree(120) }.getOrNull()
            val node = tree?.nodes?.singleOrNull { it.clickable && !it.password && !it.editable &&
                it.label.isNotBlank() && it.label.equals(point.label, true) &&
                point.pointerX in it.leftPx.toFloat()..it.rightPx.toFloat() && point.pointerY in it.topPx.toFloat()..it.bottomPx.toFloat() }
            val result = if (node != null) backend.call("tap", buildJsonObject {
                put("node_id", node.id)
                put("epoch_id", tree.epochId)
            }) else null
            val reply = result?.payload?.get("detail")?.jsonPrimitive?.contentOrNull
                ?: result?.payload?.get("error")?.jsonPrimitive?.contentOrNull ?: "I need a current highlighted button. Say its name."
            return ReflexResult(true, reply, "highlight_click", fastSpeech = true)
        }

        val chatInstruction = ScreenCommands.chatInstruction(raw, SkydiveAccessibilityService.foregroundPackage())
        if (chatInstruction != null) {
            val result = ai.skydive.agent.automation.SmartTaskPilot.executeMessageOrder(context, chatInstruction, autoSend = false)
            return ReflexResult(true, result.detail, "chat_draft", fastSpeech = true)
        }

        // 2b-ii. Instant <20ms button click ('click OK button', 'click on the reel button', 'tap Allow')
        // Checked BEFORE InstantIntentRouter so "click reel button on Instagram" never hijacks into auto-scroll!
        ai.skydive.agent.automation.SmartTaskPilot.parseInstantButtonClick(raw)?.let { btnLabel ->
            val res = ai.skydive.agent.automation.SmartTaskPilot.executeInstantButtonClick(
                context,
                btnLabel
            )
            return ReflexResult(true, res.detail, "instant_click($btnLabel)", fastSpeech = true)
        }

        // 2b-iii. Reels / Shorts auto-scroll reflex BEFORE YouTube extraction so Instagram Lite never hijacks YouTube
        val reelMatch = ai.skydive.agent.capabilities.InstantIntentRouter.parseAction(raw)
        if (reelMatch?.kind == "settings_page") {
            val result = ai.skydive.agent.capabilities.SystemSettingsHub.openSystemPanel(context, reelMatch.target)
            return ReflexResult(true, result.detail, reelMatch.kind, fastSpeech = true)
        }
        if (reelMatch != null && (reelMatch.kind == "reels_autoscroll" || reelMatch.kind == "reels_autoscroll_stop")) {
            val svc = SkydiveAccessibilityService.instance
            val reply = if (reelMatch.kind == "reels_autoscroll_stop") {
                ai.skydive.agent.capabilities.InstantIntentRouter.dispatch(context, reelMatch)
                if (hi) "रील्स ऑटो-स्क्रॉल बंद कर दिया।" else "Stopped Reels auto-scroll."
            } else if (svc == null) {
                if (hi) "रील्स ऑटो-स्क्रॉल के लिए Settings → Permissions में Screen Control चालू करें।"
                else "Enable Screen Control in Settings → Permissions first."
            } else {
                val res = svc.toggleReelsAutoScroll(
                    enable = true,
                    appName = reelMatch.target,
                    autoLoop = true,
                )
                val ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                if (ok) {
                    if (hi) {
                        "वीडियो खत्म होने का संकेत देख रहा हूँ।"
                    } else {
                        "I’ll wait for each video to finish."
                    }
                } else {
                    res["detail"]?.jsonPrimitive?.contentOrNull
                        ?: res["status"]?.jsonPrimitive?.contentOrNull
                        ?: "Open a reel, check Screen Control and make sure JARVIS AI is not paused."
                }
            }
            return ReflexResult(true, reply, reelMatch.kind, fastSpeech = true)
        }

        // 2b-iv. Smooth autonomous Messenger / Instagram / WhatsApp / Telegram messaging
        ai.skydive.agent.automation.SmartTaskPilot.parseMessageOrder(raw)?.let { order ->
            val autoSend = ai.skydive.agent.core.AgentPrefs.isHandsFreeQuickSendEnabled(context)
            val res = ai.skydive.agent.automation.SmartTaskPilot.executeMessageOrder(context, order, autoSend = autoSend)
            return ReflexResult(true, res.detail, "smart_message(${order.appKey}:${order.recipient})", fastSpeech = true)
        }

        // 2b-v. Zero-millisecond Live Screen Watch ('what do you see on my screen?', wallpaper / Facebook / any app)
        if (norm.contains("what do you see") || norm.contains("what does you see") ||
            norm.contains("what's on my screen") || norm.contains("whats on my screen") ||
            norm.contains("what is on my screen") || norm.contains("screen pe kya") ||
            norm.contains("mere screen") || raw.contains("स्क्रीन पर क्या")
        ) {
            val snap = ai.skydive.agent.vision.LiveScreenMemoryEngine.getFreshSnapshot(
                context,
                maxAgeMs = 1_200L,
                ensureJpeg = false
            )
            val reply = snap?.toInstantSpokenSummary(hindi = hi)
                ?: if (hi) "स्क्रीन देखने के लिए Permissions में Screen Control चालू कर दीजिए।"
                else "Turn on Screen Control in Permissions so I can watch your screen."
            return ReflexResult(true, reply, "zero_gap_screen_watch", fastSpeech = true)
        }

        // 2c. Instant <20ms Screen Control & Navigation Reflexes (scroll, swipe, back, home, tap <text>, type <text>, HUD numbers, screenshot)
        tryHandleScreenControl(context, backend, raw, norm, hi)?.let { return it }

        // 3. Conversational awareness
        ai.skydive.agent.core.JarvisIdentity.reply(context, JarvisPlan.command(raw))?.let {
            return ReflexResult(true, it, "identity", fastSpeech = true)
        }
        tryHandleConversation(raw, norm, hi)?.let { return it }

        // 4. Hardware Torch / Flashlight, Timers & Alarms
        tryHandleTorchTimerAndAlarm(context, backend, raw, norm, hi)?.let { return it }

        // 5. Live phone facts (time, date, battery %, Wi-Fi status, connection status)
        tryHandleLivePhoneFacts(context, raw, norm, hi)?.let { return it }

        // 5b. Owner Profile quick recall ("who am I?", "what is my name?", "what do I do?", "my instructions")
        tryHandleOwnerProfileQuery(context, norm, hi)?.let { return it }

        // 5c. Camera capture + Set Wallpaper ("open camera and capture photo and save as wallpaper")
        tryHandleCameraAndWallpaper(backend, raw, norm, hi)?.let { return it }

        // 5d. Email draft composer ("send email to alex@example.com saying Hello")
        tryHandleEmailDraft(backend, raw, norm, hi)?.let { return it }

        // 6. Remember alias ("remember my father is Rajesh 9876543210") OR personal memory facts
        REMEMBER_ALIAS_REGEX.matchEntire(raw)?.let { m ->
            val alias = m.groupValues[1].trim()
            val rest = m.groupValues[2].trim()
            val phoneToken = Regex("""[+]?\d[\d\s-]{6,}""").find(rest)?.value?.trim().orEmpty()
            val nameToken = rest.replace(phoneToken, "").trim().ifBlank { alias }
            val entry = ContactsAndCommsHub.saveAlias(context, alias, nameToken, phoneToken)
            val reply = if (hi) {
                "याद रख लिया — ${entry.alias} अब ${entry.contactName} से जुड़े हैं।"
            } else {
                "Got it — I'll remember ${entry.alias} as ${entry.contactName}."
            }
            return ReflexResult(true, reply, "save_alias(${entry.alias})")
        }
        REMEMBER_FACT_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()?.let { fact ->
            val pinAlways = raw.trim().lowercase(Locale.US).startsWith("always remember")
            val mode = if (pinAlways) ai.skydive.agent.core.MemoryMode.ALWAYS else ai.skydive.agent.core.MemoryMode.PASSIVE
            val saved = ai.skydive.agent.core.PersonalMemory.rememberFact(context, fact, mode = mode)
            val reply = if (saved) {
                if (hi) "याद रख लिया: $fact।" else if (pinAlways) "Pinned to always-on memory: $fact." else "Saved to memory: $fact."
            } else {
                if (hi) "सुरक्षा कारणों से पासवर्ड या API की सेव नहीं करता।" else "For your security, I don't save passwords, OTPs, or keys in memory."
            }
            return ReflexResult(true, reply, "memory_save", fastSpeech = true)
        }
        FORGET_FACT_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()?.let { q ->
            val removed = ai.skydive.agent.core.PersonalMemory.forgetFactMatching(context, q)
            val reply = if (removed > 0) {
                if (hi) "ठीक है, \"$q\" से जुड़ी याद हटा दी।" else "Removed \"$q\" from your memory."
            } else {
                if (hi) "मेमोरी में \"$q\" नहीं मिला।" else "I didn't find anything matching \"$q\" in memory."
            }
            return ReflexResult(true, reply, "memory_forget", fastSpeech = true)
        }
        if (norm in setOf("undo memory", "undo last memory", "restore memory", "मेमोरी अनडू करो")) {
            val undone = ai.skydive.agent.core.MemoryStore.undo(context)
            val reply = if (undone != null) {
                if (hi) "आख़िरी मेमोरी बदलाव वापस कर दिया।" else "Undid the last memory change (${undone.description.take(40)})."
            } else {
                if (hi) "वापस करने के लिए कोई हालिया मेमोरी बदलाव नहीं है।" else "Nothing recent to undo in memory."
            }
            return ReflexResult(true, reply, "memory_undo", fastSpeech = true)
        }
        if (norm.startsWith("search memory for ") || norm.startsWith("find in memory ")) {
            val q = Regex("(?i)^(?:search\\s+memory\\s+for|find\\s+in\\s+memory)\\s+").replace(raw, "").trim()
            val hits = ai.skydive.agent.core.MemoryStore.searchRanked(context, q, limit = 3)
            val reply = if (hits.isEmpty()) {
                "No memory matched \"$q\"."
            } else {
                "Memory matches: ${hits.joinToString("; ") { "${it.description}: ${it.text.take(60)}" }}."
            }
            return ReflexResult(true, reply, "memory_search", fastSpeech = true)
        }
        if (norm in setOf("what do you remember", "my memory", "show memory", "meri memory", "क्या याद है")) {
            val all = ai.skydive.agent.core.MemoryStore.listAll(context)
            val last = ai.skydive.agent.core.PersonalMemory.lastMedia(context)
            val reply = buildString {
                if (last != null) append("Last played: ${last.first}. ")
                val pinned = all.filter { it.mode == ai.skydive.agent.core.MemoryMode.ALWAYS }
                if (pinned.isNotEmpty()) append("Always: ${pinned.take(3).joinToString("; ") { it.description }}. ")
                val smart = all.filter { it.mode == ai.skydive.agent.core.MemoryMode.PASSIVE }
                if (smart.isNotEmpty()) append("Smart (${smart.size}): ${smart.take(3).joinToString("; ") { it.description }}.")
                if (isEmpty()) append(if (hi) "अभी कोई व्यक्तिगत नोट सेव नहीं है। बोलिए 'याद रखना ...'।" else "Nothing saved yet. Say 'remember I like ...' anytime.")
            }.trim()
            return ReflexResult(true, reply, "memory_recall", fastSpeech = true)
        }
        if (norm in setOf("play it again", "continue watching", "play last video", "resume video", "dobara chalao", "फिर से चलाओ")) {
            val last = ai.skydive.agent.core.PersonalMemory.lastMedia(context)
            if (last != null) {
                val res = backend.call("youtube_search", buildJsonObject {
                    put("query", last.first)
                    put("auto_play", true)
                })
                val reply = if (res.isError) {
                    res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Couldn't replay \"${last.first}\" right now."
                } else {
                    JarvisContextMemory.recordSearchOrMedia(last.first, "YouTube")
                    res.payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Playing \"${last.first}\" again."
                }
                return ReflexResult(true, reply, "replay_last(${last.first})", shouldPauseVoiceLoop = false)
            }
        }

        // 7. Calling contacts/aliases -> dialer preview + 1-tap Confirm Call card
        val negatedCall = norm.startsWith("don't call") || norm.startsWith("do not call") || norm.startsWith("never call")
        val callTarget = if (negatedCall) null else (
            CALL_EN_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()?.trim(',', '.')
                ?: CALL_HI_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()?.trim(',', '.')
        )
        if (!callTarget.isNullOrBlank() && callTarget.lowercase(Locale.US) !in setOf("button", "pad", "history", "log")) {
            val resolvedAlias = ai.skydive.agent.capabilities.ImportantContacts.existing(context, callTarget)
            val queryToDial = resolvedAlias?.phoneNumber?.ifBlank { resolvedAlias.alias } ?: callTarget
            val res = backend.call("call_contact", buildJsonObject {
                put("query_or_number", queryToDial)
                put("confirmed", false)
            })
            val msg = res.payload["prompt"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: "Opening dialer for $callTarget."
            return ReflexResult(true, msg, "call_contact($callTarget)")
        }

        // 8. WhatsApp message drafting + 1-tap Confirm Send card
        val waMatch = WHATSAPP_HI_REGEX.matchEntire(raw)?.let { it.groupValues[1].trim() to it.groupValues[2].trim() }
            ?: WHATSAPP_EN_REGEX.matchEntire(raw)?.let { it.groupValues[1].trim() to it.groupValues[2].trim() }
        if (waMatch != null) {
            val (target, msgBody) = waMatch
            val res = backend.call("whatsapp_message", buildJsonObject {
                put("contact_or_number", target)
                put("message", msgBody)
                put("send_now", true)
                put("confirmed", false)
            })
            val reply = res.payload["prompt"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: "Pre-filled your WhatsApp message for $target."
            return ReflexResult(true, reply, "whatsapp_message($target)")
        }

        // 8b. Contextual Follow-Up & Ordinal Resolution ("play the first result", "play the second one", "search for AI news", "play Mahabharat" while YouTube is open!)
        JarvisContextMemory.resolveContextualCommand(raw)?.let { ctxCmd ->
            when (ctxCmd) {
                is JarvisContextMemory.ContextualResolution.SelectOrdinalScreenItem -> {
                    val t0 = System.currentTimeMillis()
                    val res = backend.call("select_screen_item", buildJsonObject {
                        put("index", ctxCmd.ordinalIndex1Based)
                    })
                    ai.skydive.agent.voice.JarvisSessionManager.recordToolExecutionLatency(System.currentTimeMillis() - t0, !res.isError)
                    val reply = if (!res.isError) {
                        res.payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Selected result #${ctxCmd.ordinalIndex1Based}."
                    } else {
                        res.payload["error"]?.jsonPrimitive?.contentOrNull
                            ?: res.payload["detail"]?.jsonPrimitive?.contentOrNull
                            ?: "I couldn't select result #${ctxCmd.ordinalIndex1Based} — make sure Screen Control is enabled and results are visible."
                    }
                    return ReflexResult(true, reply, "select_screen_item(${ctxCmd.ordinalIndex1Based})", shouldPauseVoiceLoop = false)
                }
                is JarvisContextMemory.ContextualResolution.YouTubeAction -> {
                    val q = cleanMediaQuery(ctxCmd.query).ifBlank { ctxCmd.query }
                    ai.skydive.agent.core.PersonalMemory.recordMedia(context, q, "com.google.android.youtube")
                    val t0 = System.currentTimeMillis()
                    val res = backend.call("youtube_search", buildJsonObject {
                        put("query", q)
                        put("auto_play", ctxCmd.autoPlay)
                    })
                    ai.skydive.agent.voice.JarvisSessionManager.recordToolExecutionLatency(System.currentTimeMillis() - t0, !res.isError)
                    if (!res.isError) {
                        JarvisContextMemory.recordSearchOrMedia(q, "YouTube", "com.google.android.youtube")
                    }
                    val reply = if (res.isError) {
                        res.payload["error"]?.jsonPrimitive?.contentOrNull
                            ?: res.payload["detail"]?.jsonPrimitive?.contentOrNull
                            ?: "Couldn't open YouTube search for \"$q\"."
                    } else {
                        res.payload["detail"]?.jsonPrimitive?.contentOrNull
                            ?: if (ctxCmd.autoPlay) "Playing \"$q\" on YouTube." else "Searching YouTube for \"$q\"."
                    }
                    return ReflexResult(true, reply, "youtube_search($q,auto=${ctxCmd.autoPlay})", shouldPauseVoiceLoop = false)
                }
                is JarvisContextMemory.ContextualResolution.SpotifyOrMusicAction -> {
                    val q = cleanMediaQuery(ctxCmd.query).ifBlank { ctxCmd.query }
                    val t0 = System.currentTimeMillis()
                    val res = backend.call("play_music", buildJsonObject {
                        put("query", q)
                        if (!ctxCmd.appPackage.isNullOrBlank()) put("app_package", ctxCmd.appPackage)
                    })
                    ai.skydive.agent.voice.JarvisSessionManager.recordToolExecutionLatency(System.currentTimeMillis() - t0, !res.isError)
                    if (!res.isError) JarvisContextMemory.recordSearchOrMedia(q)
                    val reply = if (res.isError) {
                        res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Couldn't play \"$q\"."
                    } else {
                        res.payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Playing \"$q\"."
                    }
                    return ReflexResult(true, reply, "play_music($q)", shouldPauseVoiceLoop = false)
                }
                is JarvisContextMemory.ContextualResolution.WebSearchAction -> {
                    val q = ctxCmd.query
                    val encoded = URLEncoder.encode(q, StandardCharsets.UTF_8.name())
                    val t0 = System.currentTimeMillis()
                    val res = backend.call("open_url", buildJsonObject {
                        put("url", "https://www.google.com/search?q=$encoded")
                    })
                    ai.skydive.agent.voice.JarvisSessionManager.recordToolExecutionLatency(System.currentTimeMillis() - t0, !res.isError)
                    if (!res.isError) JarvisContextMemory.recordSearchOrMedia(q, "Browser")
                    val reply = if (!res.isError) {
                        if (hi) "\"$q\" सर्च कर दिया।" else "Searching for \"$q\"."
                    } else {
                        res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Couldn't open browser search right now."
                    }
                    return ReflexResult(true, reply, "web_search($q)", shouldPauseVoiceLoop = false)
                }
                is JarvisContextMemory.ContextualResolution.RewrittenCommand -> Unit
            }
        }

        // 9. Instant Music/Spotify/YT Music compound play ("open music and play hanuman chalisa") -> ONE atomic call!
        extractMusicPlayRequest(raw)?.let { (songRaw, appPkg) ->
            val song = cleanMediaQuery(songRaw).ifBlank { songRaw }
            ai.skydive.agent.core.PersonalMemory.recordMedia(context, song, appPkg.orEmpty())
            val res = backend.call("play_music", buildJsonObject {
                put("query", song)
                if (!appPkg.isNullOrBlank()) put("app_package", appPkg)
            })
            if (!res.isError) {
                JarvisContextMemory.recordSearchOrMedia(song, if (appPkg?.contains("spotify") == true) "Spotify" else "Music", appPkg.orEmpty())
            }
            val reply = if (res.isError) {
                res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Couldn't play \"$song\"."
            } else {
                res.payload["detail"]?.jsonPrimitive?.contentOrNull
                    ?: if (hi) "\"$song\" चला रहा हूँ।" else "Playing \"$song\"."
            }
            return ReflexResult(true, reply, "play_music($song)", shouldPauseVoiceLoop = false)
        }

        // 9a. Instant YouTube deep-link search & autoplay
        val ytQuery = extractYouTubeQuery(raw)
        if (!ytQuery.isNullOrBlank()) {
            ai.skydive.agent.core.PersonalMemory.recordMedia(context, ytQuery, "com.google.android.youtube")
            val autoPlay = !norm.contains("search") && !norm.contains("find")
            val res = backend.call("youtube_search", buildJsonObject {
                put("query", ytQuery)
                put("auto_play", autoPlay)
            })
            if (!res.isError) {
                JarvisContextMemory.recordSearchOrMedia(ytQuery, "YouTube", "com.google.android.youtube")
            }
            val reply = if (res.isError) {
                res.payload["error"]?.jsonPrimitive?.contentOrNull
                    ?: res.payload["detail"]?.jsonPrimitive?.contentOrNull
                    ?: "Couldn't open YouTube for \"$ytQuery\"."
            } else {
                res.payload["detail"]?.jsonPrimitive?.contentOrNull
                    ?: if (hi) "यूट्यूब पर $ytQuery खोल दिया।" else if (autoPlay) "Playing \"$ytQuery\" on YouTube." else "Searching YouTube for \"$ytQuery\"."
            }
            return ReflexResult(true, reply, "youtube_search($ytQuery)", shouldPauseVoiceLoop = false)
        }

        // 9b. Instant Google / Chrome web search
        WEB_SEARCH_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { webQ ->
            val encoded = URLEncoder.encode(webQ, StandardCharsets.UTF_8.name())
            val res = backend.call("open_url", buildJsonObject {
                put("url", "https://www.google.com/search?q=$encoded")
            })
            if (!res.isError) JarvisContextMemory.recordSearchOrMedia(webQ, "Chrome", "com.android.chrome")
            return ReflexResult(
                true,
                if (!res.isError) "Searching Google for \"$webQ\"." else "Couldn't open browser search right now.",
                "web_search($webQ)",
                shouldPauseVoiceLoop = false
            )
        }

        // 10. Music & Media Controls (handles "stop music", "pause music", AND "play <song>" with YouTube autoplay fallback!)
        tryHandleMusicAndMedia(context, backend, raw, norm, hi)?.let { return it }

        // 11. Ad Skip & Auto-Skip toggles (now handles "stop skipping ads" cleanly!)
        if (norm in setOf("skip ad", "skip ads", "skip this ad", "skip video ad", "skip", "skip karo", "ऐड स्किप करो", "एड स्किप करो", "एड हटाओ", "ऐड हटाओ")) {
            val res = backend.call("skip_ad", JsonObject(emptyMap()))
            val reply = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: "No skippable ad visible right now."
            return ReflexResult(true, reply, "skip_ad")
        }
        if (norm in setOf("auto skip on", "turn on auto skip", "enable auto skip", "skip ads automatically", "ऑटो स्किप चालू करो")) {
            val res = backend.call("set_auto_skip_ads", buildJsonObject { put("enabled", true) })
            return ReflexResult(true, res.payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Auto-skip ads turned on.", "set_auto_skip_ads(true)")
        }
        if (norm in setOf("auto skip off", "turn off auto skip", "disable auto skip", "stop skipping ads", "ऑटो स्किप बंद करो", "auto skip band karo")) {
            val res = backend.call("set_auto_skip_ads", buildJsonObject { put("enabled", false) })
            return ReflexResult(true, res.payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Auto-skip ads turned off.", "set_auto_skip_ads(false)")
        }

        // 12. Screen OCR & Clipboard copy/paste
        if (norm in setOf(
                "ocr screen", "scan screen", "scan screen text", "extract screen text",
                "extract text from screen", "copy text on screen", "copy screen text",
                "स्क्रीन का टेक्स्ट कॉपी करो"
            )
        ) {
            val res = backend.call("extract_screen_text", buildJsonObject {
                put("script", "auto")
                put("copy_to_clipboard", true)
            })
            val extracted = res.payload["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val reply = if (!res.isError && extracted.isNotEmpty()) {
                val preview = extracted.replace('\n', ' ').take(110)
                "Copied screen text to your clipboard: \"$preview\"."
            } else {
                res.payload["error"]?.jsonPrimitive?.contentOrNull
                    ?: res.payload["detail"]?.jsonPrimitive?.contentOrNull
                    ?: "Couldn't detect readable text on screen."
            }
            return ReflexResult(true, reply, "extract_screen_text")
        }

        if (norm == "paste" || norm == "paste text" || raw == "पेस्ट करो") {
            val res = backend.call("paste_text", JsonObject(emptyMap()))
            val reply = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: "Pasted from your clipboard."
            return ReflexResult(true, reply, "paste_text")
        }
        COPY_TEXT_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { toCopy ->
            if (!norm.startsWith("copy connect") && !norm.startsWith("copy json")) {
                backend.call("set_clipboard", buildJsonObject { put("text", toCopy) })
                return ReflexResult(
                    true,
                    if (hi) "क्लिपबोर्ड पर कॉपी कर दिया।" else "Copied \"$toCopy\" to your clipboard.",
                    "set_clipboard"
                )
            }
        }

        // 13. System Settings (volume, brightness, DND, Wi-Fi / Bluetooth / Battery / Display / Storage quick panels)
        tryHandleSettingsAndPanels(context, raw, norm, hi)?.let { return it }

        // 14. On-device offline background removal for latest photo
        if ((norm.contains("remove background") || norm.contains("remove bg") || raw.contains("बैकग्राउंड हटाओ")) &&
            (norm.contains("latest photo") || norm.contains("last photo") || norm.contains("recent photo") || raw.contains("फ़ोटो") || raw.contains("फोटो"))
        ) {
            val latestImg = MediaAndFileHub.listMediaFiles(context, "image", 1).firstOrNull()
                ?: return ReflexResult(
                    true,
                    if (hi) "गैलरी में कोई हालिया फ़ोटो नहीं मिली।" else "I couldn't find a recent photo — check Files & Videos permission.",
                    "remove_bg_no_photo"
                )
            val res = backend.call("remove_background", buildJsonObject { put("input_path_or_uri", latestImg.contentUri) })
            val reply = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: "Removed the background and saved it to Pictures/Skydive."
            return ReflexResult(true, reply, "remove_background(latest)")
        }

        // 15. Safe file delete -> triggers 1-tap Confirm Trash card
        DELETE_FILE_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { query ->
            val found = MediaAndFileHub.searchFiles(context, query, emptyList(), 1).firstOrNull()
            if (found != null) {
                val res = backend.call("delete_file", buildJsonObject {
                    put("path", found.path)
                    put("permanent", false)
                    put("confirmed", false)
                })
                val reply = res.payload["prompt"]?.jsonPrimitive?.contentOrNull
                    ?: res.payload["detail"]?.jsonPrimitive?.contentOrNull
                    ?: "Confirm to move ${found.name} to Trash."
                return ReflexResult(true, reply, "delete_file_confirm(${found.name})")
            }
        }

        // 16. Live Notifications summary ("read my notifications", "any new notifications")
        if (norm in setOf("read notifications", "read my notifications", "check notifications", "any notifications", "what notifications do i have", "नोटिफिकेशन पढ़ो")) {
            if (SkydiveNotificationService.isEnabled(context)) {
                val items = SkydiveNotificationService.getActiveSnapshots(context, limit = 4)
                val reply = if (items.isEmpty()) {
                    if (hi) "अभी कोई नई नोटिफिकेशन नहीं है।" else "You have no active notifications right now."
                } else {
                    val summary = items.joinToString("; ") { "${it.appLabel}: ${it.title.ifBlank { it.text }}" }
                    "Recent notifications — $summary."
                }
                return ReflexResult(true, reply, "get_notifications")
            } else {
                backend.call("global_action", buildJsonObject { put("action", "notifications") })
                return ReflexResult(true, "Opened your notification shade (enable Notification Reader in Permissions for hands-free reading).", "global_action(notifications)")
            }
        }

        // 17. "What's on my screen?" instant summary
        if (norm.contains("what's on my screen") ||
            norm.contains("whats on my screen") ||
            norm.contains("what is on my screen") ||
            norm.contains("what's on screen") ||
            norm.contains("read my screen") ||
            norm.contains("screen pe kya hai") ||
            norm.contains("screen par kya hai") ||
            raw.contains("स्क्रीन पर क्या है")
        ) {
            val summary = SkydiveAccessibilityService.instance?.quickScreenSummary()
                ?: if (hi) {
                    "स्क्रीन देखने के लिए Permissions में Screen Control चालू कर दीजिए।"
                } else {
                    "Turn on Screen Control in Permissions so I can see what's on your screen."
                }
            return ReflexResult(true, summary, "quick_screen_summary")
        }

        // 18. "Find my latest video" / recent videos lookup
        if (norm.contains("latest video") ||
            norm.contains("recent video") ||
            norm.contains("find my video") ||
            norm.contains("naya video") ||
            raw.contains("लेटेस्ट वीडियो") ||
            raw.contains("नया वीडियो")
        ) {
            val videos = MediaAndFileHub.listMediaFiles(context, "video", 3)
            val reply = if (videos.isEmpty()) {
                if (hi) {
                    "अभी कोई वीडियो नहीं मिला। कृपया Files & Videos की अनुमति जाँचें।"
                } else {
                    "I couldn't find any videos yet — make sure Files & Videos access is turned on."
                }
            } else {
                val top = videos.first()
                val mb = String.format(Locale.US, "%.1f MB", top.sizeBytes / (1024.0 * 1024.0))
                val secs = top.durationMs / 1000L
                val durLabel = if (secs > 0) " (${secs / 60}:${String.format(Locale.US, "%02d", secs % 60)})" else ""
                if (hi) {
                    "आपका सबसे नया वीडियो है \"${top.name}\"$durLabel, साइज $mb। क्या इसे YouTube पर शेयर करूँ?"
                } else {
                    "Your latest video is \"${top.name}\"$durLabel, $mb. Want me to share it to YouTube?"
                }
            }
            return ReflexResult(true, reply, "latest_video_lookup")
        }

        // 19. Arora-inspired Native Android Window Control (now safely handles "Chrome band karo"!)
        tryHandleWindowControl(backend, raw, norm, hi)?.let { return it }

        // 20. System Global Actions (home, back, recents, notifications, quick settings, lock screen, screenshot)
        when {
            norm in setOf("home", "go home", "home screen", "होम", "होम स्क्रीन") -> {
                backend.call("global_action", buildJsonObject { put("action", "home") })
                return ReflexResult(true, if (hi) "होम स्क्रीन पर जा रहा हूँ।" else pick("Heading home.", "Taking you home."), "global_action(home)")
            }
            norm in setOf("back", "go back", "पीछे", "पीछे जाओ", "वापस", "वापस जाओ") -> {
                backend.call("global_action", buildJsonObject { put("action", "back") })
                return ReflexResult(true, if (hi) "पीछे जा रहा हूँ।" else pick("Going back.", "Stepping back."), "global_action(back)")
            }
            norm in setOf("recents", "recent apps", "रीसेंट", "रीसेंट ऐप्स") -> {
                backend.call("global_action", buildJsonObject { put("action", "recents") })
                return ReflexResult(true, if (hi) "रीसेंट ऐप्स दिखा रहा हूँ।" else "Opening your recent apps.", "global_action(recents)")
            }
            norm in setOf("notifications", "open notifications", "नोटिफिकेशन", "नोटिफिकेशन खोलो") -> {
                backend.call("global_action", buildJsonObject { put("action", "notifications") })
                return ReflexResult(true, if (hi) "नोटिफिकेशन खोल रहा हूँ।" else "Pulling down notifications.", "global_action(notifications)")
            }
            norm in setOf("quick settings", "open quick settings", "control center", "क्विक सेटिंग्स") -> {
                backend.call("global_action", buildJsonObject { put("action", "quick_settings") })
                return ReflexResult(true, if (hi) "क्विक सेटिंग्स खोल रहा हूँ।" else "Opening quick settings.", "global_action(quick_settings)")
            }
            norm in setOf("lock screen", "lock phone", "lock my phone", "फ़ोन लॉक करो", "स्क्रीन लॉक करो") -> {
                val res = backend.call("global_action", buildJsonObject { put("action", "lock_screen") })
                val msg = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                    ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                    ?: "Locked your screen."
                return ReflexResult(true, msg, "global_action(lock_screen)")
            }
            norm in setOf("take screenshot", "take a screenshot", "screenshot", "स्क्रीनशॉट लो") -> {
                val res = backend.call("global_action", buildJsonObject { put("action", "take_screenshot") })
                val msg = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                    ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                    ?: "Took a screenshot."
                return ReflexResult(true, msg, "global_action(take_screenshot)")
            }
            norm in setOf("zoom in", "pinch zoom in", "ज़ूम इन") -> {
                val res = backend.call("pinch_zoom", buildJsonObject { put("scale", 1.8) })
                return ReflexResult(true, res.payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Zoomed in.", "pinch_zoom(1.8)")
            }
            norm in setOf("zoom out", "pinch zoom out", "ज़ूम आउट") -> {
                val res = backend.call("pinch_zoom", buildJsonObject { put("scale", 0.55) })
                return ReflexResult(true, res.payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Zoomed out.", "pinch_zoom(0.55)")
            }
        }

        // 21. Scrolling (verified!)
        val scrollDir = when {
            norm == "down" || norm.contains("scroll down") || norm.contains("niche scroll") ||
                norm.contains("नीचे स्क्रॉल") || norm == "नीचे" || norm == "नीचे जाओ" -> "down"
            norm == "up" || norm.contains("scroll up") || norm.contains("upar scroll") ||
                norm.contains("ऊपर स्क्रॉल") || norm == "ऊपर" || norm == "ऊपर जाओ" -> "up"
            norm.contains("scroll left") || norm.contains("बाएं स्क्रॉल") -> "left"
            norm.contains("scroll right") || norm.contains("दाएं स्क्रॉल") -> "right"
            else -> null
        }
        if (scrollDir != null) {
            val res = backend.call("scroll", buildJsonObject { put("direction", scrollDir) })
            val reply = if (!res.isError) {
                if (hi) "स्क्रॉल कर दिया।" else pick("Scrolling $scrollDir.", "Moved $scrollDir.")
            } else {
                res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Turn on Screen Control in Permissions to scroll."
            }
            return ReflexResult(true, reply, "scroll($scrollDir)")
        }

        // 22. Explicit URL / domain open ("open youtube.com", "go to github.com")
        tryHandleOpenUrl(context, raw, norm, hi)?.let { return it }

        // 22b. Explicit App Launching ("open youtube", "open settings", "youtube kholo", "यूट्यूब खोलो")
        // If no installed app matches (e.g. "open Reels", "open Profile"), fall back to tapping it on screen!
        val explicitApp = extractAppLaunchTarget(raw)
        if (explicitApp != null) {
            val t0 = System.currentTimeMillis()
            val res = backend.call("open_app", buildJsonObject { put("app", explicitApp) })
            ai.skydive.agent.voice.JarvisSessionManager.recordToolExecutionLatency(System.currentTimeMillis() - t0, !res.isError)
            if (!res.isError) {
                val openedPkg = res.payload["package"]?.jsonPrimitive?.contentOrNull.orEmpty()
                JarvisContextMemory.recordAppOpened(explicitApp, openedPkg)
                val reply = if (hi) pick("$explicitApp खुल गया।", "$explicitApp ओपन कर दिया।") else pick("$explicitApp is open.", "Opened $explicitApp.")
                return ReflexResult(true, reply, "open_app($explicitApp)", shouldPauseVoiceLoop = false)
            }
            val onScreen = ai.skydive.agent.automation.SmartTaskPilot.executeInstantButtonClick(
                context,
                explicitApp
            )
            if (onScreen.ok) {
                return ReflexResult(true, onScreen.detail, "open_on_screen($explicitApp)", shouldPauseVoiceLoop = false)
            }
            val errDetail = res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: if (hi) "आपके फ़ोन पर $explicitApp नहीं मिला।" else "I couldn't find $explicitApp installed on this phone."
            return ReflexResult(true, errDetail, "open_app_not_found($explicitApp)", shouldPauseVoiceLoop = false)
        }

        // 23. Bare App-Name Reflex ("YouTube", "WhatsApp", "Instagram", "Camera", "Settings")
        val bareApp = resolveBareAppName(context, raw, norm)
        if (bareApp != null) {
            val t0 = System.currentTimeMillis()
            val res = backend.call("open_app", buildJsonObject { put("app", bareApp) })
            ai.skydive.agent.voice.JarvisSessionManager.recordToolExecutionLatency(System.currentTimeMillis() - t0, !res.isError)
            if (!res.isError) {
                val openedPkg = res.payload["package"]?.jsonPrimitive?.contentOrNull.orEmpty()
                JarvisContextMemory.recordAppOpened(bareApp, openedPkg)
                val reply = if (hi) pick("$bareApp खुल गया।", "$bareApp ओपन कर दिया।") else pick("$bareApp is open.", "Opened $bareApp.")
                return ReflexResult(true, reply, "open_app($bareApp)", shouldPauseVoiceLoop = false)
            }
        }

        // 24. Honest fallback only when NO cloud Gemini brain and NO AntiGem agent are available
        if (!McpState.agentConnected.value && ai.skydive.agent.core.AgentPrefs.getEffectiveGeminiApiKey(context).isEmpty()) {
            val offlineReply = ai.skydive.agent.brain.QwenLocalHub.friendlySetupHint(context, hindi = hi)
            return ReflexResult(true, offlineReply, "offline_notice", isOfflineNotice = true, fastSpeech = false)
        }

        return null
    }

    /**
     * Deterministic Multi-Step Instruction Engine (<30 ms per step, zero LLM latency or hallucination!).
     * Splits compound instructions like:
     *   - "open YouTube, set volume to 40%, and turn on torch"
     *   - "open Chrome and go to github.com"
     *   - "open Instagram and scroll down"
     *   - "tap Search then type Elon Musk"
     * Only commits when EVERY clause resolves to a real phone instruction (except trailing
     * social/message chains handled better by HybridJarvisBrain when an LLM is available).
     */
    fun splitCompoundSteps(raw: String): List<String> {
        val text = raw.trim()
        if (text.length < 7) return emptyList()
        val parts = ArrayList<String>()
        val cur = StringBuilder()
        var inQuote = false
        var i = 0
        val delimiters = listOf(
            ", and then ", ", and ", ", then ", ", aur phir ", ", aur ", ", और फिर ", ", और ",
            " and then ", " then ", " after that ", " uske baad ", " aur phir ", " और फिर ",
            " and ", " aur ", " और ", "; ", ", "
        )
        while (i < text.length) {
            val c = text[i]
            if (c == '"' || c == '“' || c == '”') {
                inQuote = !inQuote
                cur.append(c)
                i++
                continue
            }
            if (!inQuote) {
                val matched = delimiters.firstOrNull { d ->
                    i + d.length <= text.length && text.substring(i, i + d.length).equals(d, ignoreCase = true)
                }
                if (matched != null) {
                    val piece = cur.toString().trim().trimEnd('.', '!', '?')
                    if (piece.isNotEmpty()) parts.add(piece)
                    cur.setLength(0)
                    i += matched.length
                    continue
                }
            }
            cur.append(c)
            i++
        }
        val tail = cur.toString().trim().trimEnd('.', '!', '?')
        if (tail.isNotEmpty()) parts.add(tail)
        return if (parts.size in 2..6) parts else emptyList()
    }

    suspend fun tryHandleCompound(context: Context, backend: PhoneAgentBackend, raw: String): ReflexResult? {
        val steps = splitCompoundSteps(raw)
        if (steps.size < 2) return null

        // Bail out cleanly on open-ended questions or WhatsApp/FB message drafts where a step isn't a standalone verb
        val firstLow = steps.first().lowercase(Locale.US)
        if (firstLow.startsWith("who is") || firstLow.startsWith("what is") || firstLow.startsWith("explain ")) {
            return null
        }

        // Only execute deterministically when the FIRST step is clearly a direct phone command
        val leadKnown = listOf(
            "open ", "launch ", "close ", "quit ", "kill ", "go to ", "go home", "go back",
            "scroll ", "swipe ", "tap ", "click ", "press ", "type ", "write ", "enter ",
            "turn on ", "turn off ", "flashlight", "torch", "volume", "brightness", "dim",
            "mute", "unmute", "dnd ", "set timer", "set alarm", "pause", "resume", "next song",
            "previous song", "play ", "skip ad", "screenshot", "lock ", "minimize", "maximize",
            "split", "zoom ", "show numbers", "clear ", "search ", "google ", "copy ", "paste"
        ).any { firstLow.startsWith(it) || firstLow == it.trim() }
        if (!leadKnown) return null

        val completedReplies = ArrayList<String>()
        val summaries = ArrayList<String>()
        for ((idx, step) in steps.withIndex()) {
            val res = tryHandle(context, backend, step)
            if (res == null || !res.handled || res.isOfflineNotice) {
                if (completedReplies.isEmpty()) return null
                // Honest partial report — never fake completing a step that wasn't understood!
                completedReplies.add("stopped before \"$step\"")
                break
            }
            completedReplies.add(res.reply.trimEnd('.', '!'))
            summaries.add(res.actionSummary)
            if (idx < steps.lastIndex && (res.actionSummary.startsWith("open_app(") || res.actionSummary.startsWith("open_url(") || res.actionSummary.startsWith("youtube_search("))) {
                val expectedPkg = JarvisContextMemory.activeAppPackage.takeIf { res.actionSummary.startsWith("open_app(") && it.isNotBlank() }
                val svc = SkydiveAccessibilityService.instance
                if (expectedPkg != null && svc != null) {
                    svc.awaitPackageReadyBlocking(expectedPkg, maxWaitMs = 1_800L)
                    delay(280L)
                } else {
                    delay(480L)
                }
            }
        }
        val joined = if (completedReplies.size == 1) completedReplies.first() + "."
        else completedReplies.joinToString(" · ") + "."
        return ReflexResult(true, joined, "chain(${summaries.joinToString("->")})", fastSpeech = true)
    }

    private fun tryHandleOpenUrl(context: Context, raw: String, norm: String, hi: Boolean): ReflexResult? {
        // Google Maps / Play Store direct search
        val mapsMatch = Regex("""^(?:search\s+(.+?)\s+on\s+maps|directions?\s+to\s+(.+?)|navigate\s+to\s+(.+?))$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw.trim().trimEnd('.', '?', '!'))
        if (mapsMatch != null) {
            val dest = listOf(1, 2, 3).firstNotNullOfOrNull { mapsMatch.groupValues.getOrNull(it)?.takeIf(String::isNotBlank) }?.trim()
            if (!dest.isNullOrBlank()) {
                val enc = URLEncoder.encode(dest, StandardCharsets.UTF_8.name())
                val ok = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$enc")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }.getOrDefault(false)
                return ReflexResult(true, if (ok) "Opening Maps for $dest." else "Couldn't open Maps.", "maps_search($dest)")
            }
        }
        val playMatch = Regex("""^(?:search\s+(.+?)\s+on\s+(?:play\s*store|google\s*play))$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw.trim().trimEnd('.', '?', '!'))
        if (playMatch != null) {
            val q = playMatch.groupValues[1].trim()
            if (q.isNotEmpty()) {
                val enc = URLEncoder.encode(q, StandardCharsets.UTF_8.name())
                val ok = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$enc")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }.getOrDefault(false)
                return ReflexResult(true, if (ok) "Searching Play Store for $q." else "Couldn't open Play Store.", "play_store($q)")
            }
        }

        // Direct URL or domain ("open youtube.com", "go to https://github.com")
        val urlMatch = Regex("""^(?:open|launch|go\s+to|visit)\s+(https?://\S+|[a-z0-9-]+(?:\.[a-z0-9-]+)+\S*)[.?!।]*$""", RegexOption.IGNORE_CASE)
            .matchEntire(raw.trim())
        if (urlMatch != null) {
            val target = urlMatch.groupValues[1].trim().trimEnd('.', ',', ';')
            val fullUrl = if (target.startsWith("http://", true) || target.startsWith("https://", true)) target else "https://$target"
            val ok = runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fullUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            return ReflexResult(
                true,
                if (ok) (if (hi) "$target खोल रहा हूँ।" else "Opening $target.") else "Couldn't open $target.",
                "open_url($target)"
            )
        }
        return null
    }

    private fun tryHandleMacroTrigger(
        context: Context,
        backend: PhoneAgentBackend,
        raw: String,
        norm: String
    ): ReflexResult? {
        val explicitPrefix = listOf("run macro ", "start macro ", "run routine ", "macro ")
            .firstOrNull { norm.startsWith(it) }
        if (explicitPrefix != null) {
            val target = norm.removePrefix(explicitPrefix).trim()
            if (target.isNotEmpty()) {
                val res = MacroHub.runMacro(context, backend, target)
                return ReflexResult(true, res.detail, "run_macro($target)")
            }
        }

        val cleaned = norm
            .removePrefix("run ")
            .removePrefix("start ")
            .removePrefix("activate ")
            .removeSuffix(" chalu karo")
            .removeSuffix(" on karo")
            .trim()
        val matched = MacroHub.listMacros(context).firstOrNull { m ->
            m.name.equals(cleaned, ignoreCase = true) ||
                m.triggers.any { t -> t.equals(cleaned, ignoreCase = true) || t.equals(raw.trim(), ignoreCase = true) }
        } ?: return null

        val res = MacroHub.runMacro(context, backend, matched.id)
        return ReflexResult(true, res.detail, "run_macro(${matched.id})")
    }

    private fun tryHandleTorchTimerAndAlarm(
        context: Context,
        backend: PhoneAgentBackend,
        raw: String,
        norm: String,
        hi: Boolean
    ): ReflexResult? {
        // Flashlight / Torch
        when {
            norm in setOf("flashlight on", "torch on", "turn on flashlight", "turn on torch", "torch chalu karo", "flashlight chalu karo") ||
                raw.contains("टॉर्च चालू") || raw.contains("फ्लैशलाइट चालू") -> {
                val res = SystemSettingsHub.setFlashlight(context, true)
                return ReflexResult(true, if (hi && res.ok) "टॉर्च चालू कर दी।" else res.detail, "set_flashlight(true)")
            }
            norm in setOf("flashlight off", "torch off", "turn off flashlight", "turn off torch", "torch band karo", "flashlight band karo") ||
                raw.contains("टॉर्च बंद") || raw.contains("फ्लैशलाइट बंद") -> {
                val res = SystemSettingsHub.setFlashlight(context, false)
                return ReflexResult(true, if (hi && res.ok) "टॉर्च बंद कर दी।" else res.detail, "set_flashlight(false)")
            }
            norm in setOf("flashlight", "torch", "toggle flashlight", "toggle torch") -> {
                val res = SystemSettingsHub.setFlashlight(context, null)
                return ReflexResult(true, res.detail, "set_flashlight(toggle)")
            }
        }

        // Countdown Timer (English + Hindi)
        TIMER_EN_REGEX.matchEntire(raw)?.let { m ->
            val value = m.groupValues[1].toIntOrNull() ?: return@let
            val unit = m.groupValues[2].lowercase(Locale.US)
            val label = m.groupValues.getOrNull(3)?.trim()
            val seconds = when {
                unit.startsWith("hr") || unit.startsWith("hour") -> value * 3600
                unit.startsWith("min") -> value * 60
                else -> value
            }
            val res = backend.call("set_timer", buildJsonObject {
                put("seconds", seconds)
                if (!label.isNullOrBlank()) put("label", label)
            })
            val msg = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: "Timer set."
            return ReflexResult(true, msg, "set_timer(${seconds}s)")
        }
        TIMER_HI_REGEX.matchEntire(raw)?.let { m ->
            val value = m.groupValues[1].toIntOrNull() ?: return@let
            val unit = m.groupValues[2].lowercase(Locale.US)
            val seconds = when {
                unit.contains("घंट") -> value * 3600
                unit.contains("मिनट") || unit.startsWith("min") -> value * 60
                else -> value
            }
            val res = backend.call("set_timer", buildJsonObject { put("seconds", seconds) })
            val msg = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: if (hi) "$value ${m.groupValues[2]} का टाइमर शुरू कर दिया।" else "Timer started."
            return ReflexResult(true, msg, "set_timer(${seconds}s)")
        }

        // Alarm
        ALARM_EN_REGEX.matchEntire(raw)?.let { m ->
            var hour = m.groupValues[1].toIntOrNull() ?: return@let
            val minute = m.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }?.toIntOrNull() ?: 0
            val ampm = m.groupValues.getOrNull(3)?.lowercase(Locale.US)?.replace(".", "").orEmpty()
            val label = m.groupValues.getOrNull(4)?.trim()
            if (ampm == "pm" && hour in 1..11) hour += 12
            if (ampm == "am" && hour == 12) hour = 0
            val res = backend.call("set_alarm", buildJsonObject {
                put("hour", hour)
                put("minute", minute)
                if (!label.isNullOrBlank()) put("label", label)
            })
            val msg = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: "Alarm set."
            return ReflexResult(true, msg, "set_alarm($hour:$minute)")
        }

        return null
    }

    private fun tryHandleScreenControl(
        context: Context,
        backend: PhoneAgentBackend,
        raw: String,
        norm: String,
        hi: Boolean
    ): ReflexResult? {
        // Direct text typing ("type hello world", "write 'good morning'", "type AI news and press enter")
        val typeMatch = Regex("""^(type|write|enter|likho)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(raw.trim())
        val isCreativeOrTaskWrite = typeMatch != null &&
            typeMatch.groupValues[1].equals("write", ignoreCase = true) &&
            Regex("""^(?:an?\s+)?(?:email|mail|message|letter|code|script|program|poem|story|essay|article|blog|summary|report|note|reply\s+to)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(typeMatch.groupValues[2].trim())
        if (typeMatch != null && !isCreativeOrTaskWrite) {
            var body = typeMatch.groupValues[2].trim()
            val submit = Regex("""\s+(?:and\s+)?(?:press\s+enter|hit\s+enter|submit)$""", RegexOption.IGNORE_CASE).containsMatchIn(body)
            if (submit) {
                body = body.replace(Regex("""\s+(?:and\s+)?(?:press\s+enter|hit\s+enter|submit)$""", RegexOption.IGNORE_CASE), "").trim()
            }
            if ((body.startsWith("\"") && body.endsWith("\"")) || (body.startsWith("'") && body.endsWith("'"))) {
                body = body.substring(1, body.length - 1).trim()
            }
            if (body.isNotEmpty()) {
                val res = backend.call("type_text", buildJsonObject {
                    put("text", body)
                    put("submit", submit)
                })
                val reply = if (!res.isError) {
                    if (submit) "Typed \"$body\" and submitted." else "Typed \"$body\"."
                } else {
                    res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Focus a text box or turn on Screen Control first."
                }
                return ReflexResult(true, reply, "type_text(${body.take(18)})")
            }
        }
        // Directional scroll / swipe (<20ms local gesture!)
        val scrollDir = when {
            norm in setOf("scroll down", "swipe down", "page down", "neeche scroll", "neeche scroll karo", "neeche jao", "niche scroll") ||
                raw.contains("नीचे स्क्रॉल") || raw.contains("नीचे जाओ") -> "down"
            norm in setOf("scroll up", "swipe up", "page up", "upar scroll", "upar scroll karo", "upar jao") ||
                raw.contains("ऊपर स्क्रॉल") || raw.contains("ऊपर जाओ") -> "up"
            norm in setOf("swipe left", "scroll left", "left swipe", "बाएं स्वाइप") -> "left"
            norm in setOf("swipe right", "scroll right", "right swipe", "दाएं स्वाइप") -> "right"
            else -> null
        }
        if (scrollDir != null) {
            val res = backend.call("scroll", buildJsonObject { put("direction", scrollDir) })
            val reply = if (!res.isError) {
                if (hi) "हो गया।" else when (scrollDir) {
                    "down" -> pick("Scrolling down.", "Moving down.")
                    "up" -> pick("Scrolling up.", "Heading up.")
                    "left" -> "Swiped left."
                    else -> "Swiped right."
                }
            } else {
                res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Turn on Screen Control first."
            }
            return ReflexResult(true, reply, "scroll($scrollDir)")
        }

        // System global navigation actions
        val globalAction = when {
            norm in setOf("go back", "back", "navigate back", "peeche jao", "piche jao", "wapas jao") ||
                raw.contains("वापस जाओ") || raw.contains("पीछे जाओ") -> "back" to (if (hi) "वापस आ गया।" else "Back.")
            norm in setOf("go home", "home", "home screen", "go to home", "home par jao") ||
                raw.contains("होम स्क्रीन") -> "home" to (if (hi) "होम स्क्रीन पर।" else "Home.")
            norm in setOf("recent apps", "recents", "app switcher", "overview", "show recent apps") ||
                raw.contains("रीसेंट ऐप्स") -> "recents" to (if (hi) "रीसेंट ऐप्स।" else "Recent apps.")
            norm in setOf("notifications", "open notifications", "show notifications", "notification shade") ||
                raw.contains("नोटिफिकेशन खोलो") -> "notifications" to (if (hi) "नोटिफिकेशन।" else "Notifications.")
            norm in setOf("quick settings", "control center", "open quick settings") -> "quick_settings" to "Quick settings."
            norm in setOf("take screenshot", "screenshot", "capture screen") ||
                raw.contains("स्क्रीनशॉट लो") -> "take_screenshot" to (if (hi) "स्क्रीनशॉट ले लिया।" else "Screenshot captured.")
            norm in setOf("lock screen", "lock phone", "sleep screen") ||
                raw.contains("फोन लॉक करो") -> "lock_screen" to (if (hi) "फ़ोन लॉक।" else "Locked.")
            else -> null
        }
        if (globalAction != null) {
            val (actionName, okMsg) = globalAction
            val res = backend.call("global_action", buildJsonObject { put("action", actionName) })
            val reply = if (!res.isError) okMsg else (res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Turn on Screen Control first.")
            return ReflexResult(true, reply, "global_action($actionName)")
        }

        // Visual HUD badges, zoom control & clear
        if (norm in setOf("zoom in", "zoom closer", "pinch in", "ज़ूम इन", "ज़ूम करो", "zoom karo")) {
            val res = backend.call("pinch_zoom", buildJsonObject { put("scale", 1.8) })
            return ReflexResult(true, if (!res.isError) "Zoomed in." else "Turn on Screen Control first.", "pinch_zoom(1.8)")
        }
        if (norm in setOf("zoom out", "pinch out", "reset zoom", "ज़ूम आउट", "छोटा करो")) {
            val res = backend.call("pinch_zoom", buildJsonObject { put("scale", 0.55) })
            return ReflexResult(true, if (!res.isError) "Zoomed out." else "Turn on Screen Control first.", "pinch_zoom(0.55)")
        }
        if (norm in setOf("webcam zoom", "camera zoom", "open webcam", "live zoom")) {
            backend.call("open_app", buildJsonObject { put("app", "Camera") })
            return ReflexResult(true, "Opening Camera — say zoom in or zoom out anytime.", "open_camera_zoom")
        }
        if (norm in setOf("show numbers", "number buttons", "label buttons", "number screen", "show badges")) {
            val res = backend.call("show_numbered_badges", JsonObject(emptyMap()))
            val reply = if (!res.isError) "Controls numbered." else "Turn on Screen Control first."
            return ReflexResult(true, reply, "show_numbered_badges")
        }
        if (norm in setOf("clear screen", "clear overlay", "clear hud", "hide overlay", "hide hud", "clear ink", "ओवरले हटाओ")) {
            backend.call("clear_overlay", JsonObject(emptyMap()))
            McpState.clearHoloDossier()
            return ReflexResult(true, if (hi) "हटा दिया।" else "All clear.", "clear_overlay")
        }

        // Direct instant button tap ("tap Search", "click Next", "press Continue")
        val tapMatch = Regex("""^(?:tap|click|press|hit)\s+(?:on\s+)?(?:the\s+)?(.+?)(?:\s+button|\s+icon|\s+tab)?$""", RegexOption.IGNORE_CASE)
            .matchEntire(norm)
        if (tapMatch != null) {
            val target = tapMatch.groupValues[1].trim()
            if (target.isNotEmpty() && target.length <= 36 && target !in setOf("back", "home", "button", "here", "it", "this", "orb")) {
                val res = backend.call("tap_text", buildJsonObject { put("text", target) })
                val reply = if (!res.isError) {
                    if (hi) "टैप कर दिया।" else pick("Got it.", "Tapped $target.")
                } else {
                    res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Couldn't spot \"$target\" on screen."
                }
                return ReflexResult(true, reply, "tap_text($target)")
            }
        }

        return null
    }

    private fun tryHandleWindowControl(
        backend: PhoneAgentBackend,
        raw: String,
        norm: String,
        hi: Boolean
    ): ReflexResult? {
        val closeMatch = Regex("""^(?:close|quit|kill)\s+(?:the\s+)?(.+?)(?:\s+window|\s+app)?$""", RegexOption.IGNORE_CASE).matchEntire(norm)
            ?: Regex("""^(.+?)\s+(?:ko\s+)?(?:band|close)(?:\s+kar\s*do|\s+kar\s*de|\s+karo)?$""", RegexOption.IGNORE_CASE).matchEntire(norm)
            ?: Regex("""^(.+?)\s+(?:को\s+)?बंद(?:\s+कर\s*दो|\s+कर\s*दे|\s+करो)?$""").matchEntire(raw.trim().trimEnd('.', '?', '!', '।'))
        if (closeMatch != null) {
            val targetRaw = closeMatch.groupValues[1].trim()
            val mapped = HINDI_APP_ALIASES[targetRaw] ?: HINDI_APP_ALIASES[targetRaw.lowercase(Locale.US)] ?: targetRaw
            val appArg = if (mapped.lowercase(Locale.US) in setOf("this", "app", "this app", "current", "current app", "window")) null else mapped
            val res = backend.call("window_control", buildJsonObject {
                put("action", "close_window")
                if (!appArg.isNullOrBlank()) put("app", appArg)
            })
            val detail = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: if (hi) "ऐप बंद कर दिया।" else "Closed the app."
            return ReflexResult(true, detail, "window_control(close)")
        }

        val snapMatch = Regex("""^(?:snap|move|put)\s+(.+?)\s+(?:to\s+|on\s+)?(?:the\s+)?(left|right)(?:\s+side|\s+half)?$""", RegexOption.IGNORE_CASE).matchEntire(norm)
            ?: Regex("""^(.+?)\s+(?:ko\s+)?(?:to\s+)?(?:the\s+)?(left|right)(?:\s+side|\s+half)?(?:\s+mein|\s+me|\s+par|\s+pe)?(?:\s+laga\s+do|\s+laga\s+de|\s+kar\s+do|\s+rakho)?$""", RegexOption.IGNORE_CASE).matchEntire(norm)
        if (snapMatch != null) {
            val side = snapMatch.groupValues[2].lowercase(Locale.US)
            val action = if (side == "right") "snap_right" else "snap_left"
            val res = backend.call("window_control", buildJsonObject { put("action", action) })
            val detail = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: "Opened split screen."
            return ReflexResult(true, detail, "window_control($action)")
        }

        val directAction = when {
            norm in setOf("split screen", "snap left", "left side", "left half", "split", "स्प्लिट स्क्रीन") -> "snap_left"
            norm in setOf("snap right", "right side", "right half") -> "snap_right"
            norm in setOf("minimize", "minimise", "minimize app", "minimize window", "छोटा करो", "मिनिमाइज़") ||
                norm.startsWith("minimize ") || norm.startsWith("minimise ") -> "minimize_window"
            norm in setOf("maximize", "maximise", "full screen", "fullscreen", "exit split", "exit split screen", "restore", "restore window", "फुल स्क्रीन") ||
                norm.startsWith("maximize ") || norm.startsWith("restore ") -> "maximize_window"
            norm in setOf("switch app", "switch window", "last app", "previous app", "alt tab", "पिछला ऐप", "ऐप बदलो") -> "switch_window"
            norm in setOf("list windows", "open windows", "show windows", "what windows are open", "what apps are open", "खुले ऐप") -> "list_windows"
            else -> null
        } ?: return null

        val res = backend.call("window_control", buildJsonObject { put("action", directAction) })
        val detail = res.payload["detail"]?.jsonPrimitive?.contentOrNull
            ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
            ?: "Updated window."
        return ReflexResult(true, detail, "window_control($directAction)")
    }

    private fun resolveBareAppName(context: Context, raw: String, norm: String): String? {
        if (raw.length > 28 || raw.split(' ').size > 3) return null
        HINDI_APP_ALIASES[raw]?.let { return it }
        HINDI_APP_ALIASES[norm]?.let { return it }

        return runCatching {
            val now = System.currentTimeMillis()
            var map = cachedLauncherLabels
            if (map.isEmpty() || now - cachedLauncherAtMs > 60_000L) {
                val pm = context.packageManager
                val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val activities = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
                val built = HashMap<String, String>(activities.size)
                for (ri in activities) {
                    val label = ri.loadLabel(pm).toString().trim()
                    if (label.isNotEmpty()) {
                        built[label.lowercase(Locale.US)] = label
                    }
                }
                map = built
                cachedLauncherLabels = built
                cachedLauncherAtMs = now
            }
            map[norm]
        }.getOrNull()
    }

    private fun tryHandleMusicAndMedia(context: Context, backend: PhoneAgentBackend, raw: String, norm: String, hi: Boolean): ReflexResult? {
        when {
            norm in setOf("next song", "next track", "skip song", "अगला गाना") -> {
                val res = SystemSettingsHub.mediaControl(context, "next")
                return ReflexResult(true, if (hi) "अगला गाना चला रहा हूँ।" else res.detail, "media_control(next)")
            }
            norm in setOf("previous song", "previous track", "पिछला गाना") -> {
                val res = SystemSettingsHub.mediaControl(context, "previous")
                return ReflexResult(true, if (hi) "पिछला गाना चला रहा हूँ।" else res.detail, "media_control(previous)")
            }
            norm in setOf("pause music", "pause song", "stop music", "गाना रोको", "म्यूज़िक रोको", "गाना बंद करो") -> {
                val res = SystemSettingsHub.mediaControl(context, "pause")
                return ReflexResult(true, if (hi) "म्यूज़िक रोक दिया।" else res.detail, "media_control(pause)")
            }
            norm in setOf("resume music", "continue music", "गाना चालू रखो") -> {
                val res = SystemSettingsHub.mediaControl(context, "play")
                return ReflexResult(true, if (hi) "म्यूज़िक फिर से चालू कर दिया।" else res.detail, "media_control(play)")
            }
            norm in setOf("open music", "play music", "गाना चलाओ", "म्यूज़िक चलाओ") -> {
                val res = SystemSettingsHub.playMusic(context, "music")
                return ReflexResult(true, if (hi) "म्यूज़िक चला रहा हूँ।" else res.detail, "play_music")
            }
        }
        PLAY_MUSIC_EN_REGEX.matchEntire(raw)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { songRaw ->
            if (JarvisContextMemory.extractOrdinalSelection(raw) != null) return@let
            val song = cleanMediaQuery(songRaw).ifBlank { songRaw }
            if (!song.lowercase(Locale.US).contains("youtube")) {
                ai.skydive.agent.core.PersonalMemory.recordMedia(context, song)
                val res = backend.call("play_music", buildJsonObject { put("query", song) })
                if (!res.isError) JarvisContextMemory.recordSearchOrMedia(song)
                val reply = if (res.isError) {
                    res.payload["error"]?.jsonPrimitive?.contentOrNull ?: "Couldn't play \"$song\"."
                } else {
                    res.payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Playing \"$song\"."
                }
                return ReflexResult(true, reply, "play_music($song)", shouldPauseVoiceLoop = false)
            }
        }
        return null
    }

    private fun tryHandleSettingsAndPanels(context: Context, raw: String, norm: String, hi: Boolean): ReflexResult? {
        val isQuestion = listOf("what ", "why ", "how ", "is ", "are ", "can ", "does ", "do ", "tell me ").any { norm.startsWith(it) } || raw.trim().endsWith("?")
        val pctMatch = if (!isQuestion) VOLUME_PERCENT_REGEX.matchEntire(raw.trim()) else null
        if (pctMatch != null) {
            val pct = pctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: return null
            val r = SystemSettingsHub.setVolume(context, "media", levelPercent = pct)
            val reply = if (!r.ok) r.detail else if (hi) "आवाज़ $pct% कर दी।" else "Volume set to $pct%."
            return ReflexResult(true, reply, "set_volume($pct%)")
        }

        when {
            norm in setOf("volume up", "louder", "increase volume", "turn up volume", "turn volume up", "aawaz badhao", "awaz badhao") ||
                raw.contains("आवाज़ बढ़ाओ") || raw.contains("आवाज बढ़ाओ") -> {
                val r = SystemSettingsHub.setVolume(context, "media", action = "up")
                return ReflexResult(true, if (!r.ok) r.detail else if (hi) "आवाज़ बढ़ा दी।" else "Volume up.", "set_volume(up)")
            }
            norm in setOf("volume down", "quieter", "decrease volume", "lower volume", "turn down volume", "turn volume down", "aawaz kam karo", "awaz kam karo") ||
                raw.contains("आवाज़ कम करो") || raw.contains("आवाज कम करो") -> {
                val r = SystemSettingsHub.setVolume(context, "media", action = "down")
                return ReflexResult(true, if (!r.ok) r.detail else if (hi) "आवाज़ कम कर दी।" else "Volume down.", "set_volume(down)")
            }
            norm in setOf("mute", "mute volume", "silence", "चुप", "म्यूट करो") -> {
                val r = SystemSettingsHub.setVolume(context, "media", action = "mute")
                return ReflexResult(true, if (!r.ok) r.detail else if (hi) "आवाज़ म्यूट कर दी।" else "Muted.", "set_volume(mute)")
            }
            norm in setOf("unmute", "unmute volume", "अनम्यूट करो") -> {
                val r = SystemSettingsHub.setVolume(context, "media", action = "unmute")
                return ReflexResult(true, if (!r.ok) r.detail else if (hi) "आवाज़ वापस चालू कर दी।" else "Unmuted.", "set_volume(unmute)")
            }
        }

        BRIGHTNESS_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { pct ->
            val res = SystemSettingsHub.setBrightness(context, pct.coerceIn(1, 100), auto = false)
            return ReflexResult(true, res.detail, "set_brightness($pct%)")
        }
        when {
            norm in setOf("brightness up", "increase brightness", "brighter", "screen brighter") -> {
                val cur = SystemSettingsHub.getDeviceState(context).brightnessPercent.coerceIn(1, 100)
                val target = (cur + 20).coerceIn(10, 100)
                val res = SystemSettingsHub.setBrightness(context, target, auto = false)
                return ReflexResult(true, res.detail, "set_brightness($target%)")
            }
            norm in setOf("brightness down", "decrease brightness", "lower brightness", "dim screen", "dim", "darker") -> {
                val cur = SystemSettingsHub.getDeviceState(context).brightnessPercent.coerceIn(1, 100)
                val target = (cur - 20).coerceIn(5, 100)
                val res = SystemSettingsHub.setBrightness(context, target, auto = false)
                return ReflexResult(true, res.detail, "set_brightness($target%)")
            }
            norm in setOf("max brightness", "full brightness", "brightness max", "brightness full") -> {
                val res = SystemSettingsHub.setBrightness(context, 100, auto = false)
                return ReflexResult(true, res.detail, "set_brightness(100%)")
            }
            norm in setOf("low brightness", "min brightness", "minimum brightness") -> {
                val res = SystemSettingsHub.setBrightness(context, 15, auto = false)
                return ReflexResult(true, res.detail, "set_brightness(15%)")
            }
            norm in setOf("auto brightness", "adaptive brightness") -> {
                val res = SystemSettingsHub.setBrightness(context, 50, auto = true)
                return ReflexResult(true, res.detail, "set_brightness(auto)")
            }
        }

        if (norm in setOf("dnd on", "do not disturb on", "turn on dnd", "turn on do not disturb")) {
            val res = SystemSettingsHub.setDnd(context, true)
            return ReflexResult(true, res.detail, "set_dnd(true)")
        }
        if (norm in setOf("dnd off", "do not disturb off", "turn off dnd", "turn off do not disturb")) {
            val res = SystemSettingsHub.setDnd(context, false)
            return ReflexResult(true, res.detail, "set_dnd(false)")
        }

        if (isQuestion) return null
        val explicitPanelCmd = listOf("open ", "turn on ", "turn off ", "enable ", "disable ", "toggle ", "switch ")
            .any { norm.startsWith(it) } || norm.endsWith(" settings") || norm.endsWith(" panel") ||
            norm in setOf("wifi", "wi-fi", "bluetooth", "nfc", "airplane mode", "mobile data") ||
            raw.contains("चालू") || raw.contains("बंद") || raw.contains("खोलो")
        val panelTarget = if (!explicitPanelCmd) null else when {
            norm.contains("wifi") || norm.contains("wi-fi") || raw.contains("वाईफाई") -> "wifi"
            norm.contains("bluetooth") || raw.contains("ब्लूटूथ") -> "bluetooth"
            norm.contains("internet panel") || norm.contains("mobile data") -> "internet"
            norm.contains("airplane mode") -> "airplane"
            norm.contains("battery settings") || norm.contains("battery panel") -> "battery"
            norm.contains("display settings") || norm.contains("brightness settings") -> "display"
            norm.contains("storage settings") -> "storage"
            norm.contains("nfc") -> "nfc"
            norm.contains("developer options") || norm.contains("developer settings") -> "developer"
            norm.contains("location settings") || norm.contains("gps settings") -> "location"
            else -> null
        }
        if (panelTarget != null) {
            val res = SystemSettingsHub.openSystemPanel(context, panelTarget)
            return ReflexResult(true, res.detail, "open_system_panel($panelTarget)")
        }

        return null
    }

    private fun tryHandleConversation(raw: String, norm: String, hi: Boolean): ReflexResult? {
        if (norm in GREETING_EXACT || raw in GREETING_EXACT) {
            val reply = if (hi || norm == "namaste" || norm == "namaskar") {
                pick("नमस्ते। बताइए, मैं आपकी क्या सहायता कर सकता हूँ?", "जी, मैं तैयार हूँ। आज क्या करना है?")
            } else {
                pick("Hello. How may I assist you?", "Good to hear from you. What can I help with?")
            }
            return ReflexResult(true, reply, "greeting", fastSpeech = true)
        }

        if (norm.contains("how are you") || norm.contains("kaise ho") || norm.contains("kya haal") ||
            raw.contains("कैसे हो") || raw.contains("कैसे हैं")
        ) {
            val reply = if (hi || norm.contains("kaise") || norm.contains("haal")) {
                pick("मैं बिल्कुल ठीक हूँ। बताइए, क्या काम है?", "सब सुचारु चल रहा है। मैं आपकी क्या मदद करूँ?")
            } else {
                pick("Doing well, thanks. How about you?", "I'm good. How's your day going?")
            }
            return ReflexResult(true, reply, "how_are_you", fastSpeech = true)
        }

        if (norm.contains("what can you do") || norm.contains("help me") || norm == "help" ||
            norm.contains("kya kar sakte ho") || raw.contains("क्या कर सकते हो")
        ) {
            val reply = if (hi || norm.contains("kya kar")) {
                "मैं ऐप्स खोल सकता हूँ, मैक्रो रूटीन चला सकता हूँ, स्क्रीन से टेक्स्ट पढ़ (OCR) सकता हूँ, टॉर्च/टाइमर/आवाज़ कंट्रोल कर सकता हूँ, फ़ोटो का बैकग्राउंड हटा सकता हूँ, और सवालों का जवाब दे सकता हूँ।"
            } else {
                "I can open apps, chain multi-step commands, type & tap on screen, scan OCR text, toggle flashlight, set timers & alarms, control volume & brightness, call contacts, and answer questions fast."
            }
            return ReflexResult(true, reply, "capabilities", fastSpeech = true)
        }

        if (THANKS_PATTERNS.any { norm.contains(it) || raw.contains(it) }) {
            val reply = if (hi || norm.contains("shukriya") || norm.contains("dhanya")) {
                pick("कोई बात नहीं! जब चाहें बोलिए।", "हमेशा हाज़िर हूँ!")
            } else {
                pick("Anytime! Just tap if you need anything else.", "Happy to help!", "You're welcome!")
            }
            return ReflexResult(true, reply, "thanks", fastSpeech = true)
        }

        return null
    }

    private fun tryHandleCameraAndWallpaper(
        backend: PhoneAgentBackend,
        raw: String,
        norm: String,
        hi: Boolean
    ): ReflexResult? {
        val wantsWallpaper = norm.contains("wallpaper") || raw.contains("वॉलपेपर")
        val wantsCameraCapture = listOf(
            "capture photo", "capture a photo", "take photo", "take a photo",
            "click photo", "click a photo", "take picture", "take a picture",
            "take selfie", "take a selfie", "photo khicho", "photo kheecho",
            "फोटो खींचो", "फ़ोटो खींचो"
        ).any { norm.contains(it) || raw.contains(it) } ||
            (norm.contains("camera") && (norm.contains("capture") || norm.contains("take") || norm.contains("click")))

        if (wantsCameraCapture) {
            val res = backend.call("capture_photo", buildJsonObject {
                put("set_wallpaper", wantsWallpaper)
            })
            val detail = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: if (wantsWallpaper) "Opening Camera to capture and apply your wallpaper." else "Opening Camera to take a photo."
            return ReflexResult(true, detail, "capture_photo(wallpaper=$wantsWallpaper)", fastSpeech = true)
        }

        if (wantsWallpaper && (norm.contains("set") || norm.contains("save") || norm.contains("apply") || norm.contains("make") || raw.contains("लगाओ"))) {
            val target = when {
                norm.contains("lock screen") || norm.contains("lockscreen") -> "lock"
                norm.contains("home screen") || norm.contains("homescreen") -> "home"
                else -> "both"
            }
            val res = backend.call("set_wallpaper", buildJsonObject { put("target", target) })
            val detail = res.payload["detail"]?.jsonPrimitive?.contentOrNull
                ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
                ?: if (hi) "आपका वॉलपेपर अपडेट कर दिया गया है।" else "Your wallpaper has been updated."
            return ReflexResult(true, detail, "set_wallpaper($target)", fastSpeech = true)
        }
        return null
    }

    private fun tryHandleEmailDraft(
        backend: PhoneAgentBackend,
        raw: String,
        norm: String,
        hi: Boolean
    ): ReflexResult? {
        val isEmail = norm.startsWith("send email") || norm.startsWith("send an email") ||
            norm.startsWith("write email") || norm.startsWith("compose email") ||
            norm.startsWith("email ") || norm.contains("email bhejo") || raw.contains("ईमेल भेजो")
        if (!isEmail) return null

        val emailAddr = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""").find(raw)?.value.orEmpty()
        val subject = Regex("""\b(?:subject|about)\s+["']?([^"']+?)["']?(?:\s+(?:saying|body|message)\b|$)""", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val body = Regex("""\b(?:saying|message|body)\s+["']?(.+?)["']?[.?!]*$""", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        val res = backend.call("send_email", buildJsonObject {
            if (emailAddr.isNotEmpty()) put("to", emailAddr)
            if (subject.isNotEmpty()) put("subject", subject)
            if (body.isNotEmpty()) put("body", body)
        })
        val detail = res.payload["detail"]?.jsonPrimitive?.contentOrNull
            ?: res.payload["error"]?.jsonPrimitive?.contentOrNull
            ?: if (hi) "ईमेल ऐप ड्राफ्ट के साथ खोल दिया गया है।" else "Opened your email draft for review."
        return ReflexResult(true, detail, "send_email(${emailAddr.ifBlank { "draft" }})", fastSpeech = true)
    }

    private fun tryHandleOwnerProfileQuery(context: Context, norm: String, hi: Boolean): ReflexResult? {
        val name = ai.skydive.agent.core.AgentPrefs.getUserName(context)
        val role = ai.skydive.agent.core.AgentPrefs.getOwnerRole(context)
        val custom = ai.skydive.agent.core.AgentPrefs.getCustomInstructions(context)
        return when {
            norm in setOf("who am i", "what is my name", "whats my name", "my name", "mera naam kya hai") -> {
                val reply = when {
                    name.isNotBlank() && role.isNotBlank() -> if (hi) "आप $name हैं — $role।" else "You're $name — $role."
                    name.isNotBlank() -> if (hi) "आपका नाम $name है।" else "You're $name!"
                    else -> "You haven't saved your name yet — add it in Settings → Owner Profile & Instructions."
                }
                ReflexResult(true, reply, "owner_name", fastSpeech = true)
            }
            norm in setOf("what do i do", "what is my work", "my role", "about me", "main kya karta hu") -> {
                val reply = when {
                    role.isNotBlank() -> if (hi) "आपने बताया था: $role।" else "You saved: $role."
                    else -> "Add what you do in Settings → Owner Profile & Instructions and I'll tailor my replies."
                }
                ReflexResult(true, reply, "owner_role", fastSpeech = true)
            }
            norm in setOf("my custom instructions", "my instructions", "show my instructions") -> {
                val reply = if (custom.isNotBlank()) "Your custom instructions: $custom"
                else "No custom instructions saved yet — set them in Settings → Owner Profile & Instructions."
                ReflexResult(true, reply, "owner_instructions", fastSpeech = true)
            }
            else -> null
        }
    }

    private fun tryHandleLivePhoneFacts(context: Context, raw: String, norm: String, hi: Boolean): ReflexResult? {
        if (norm.contains("what time") || norm == "time" || norm.contains("time kya") ||
            norm.contains("samay kya") || raw.contains("कितने बजे") || raw.contains("समय क्या") || raw.contains("टाइम क्या")
        ) {
            val timeStr = SimpleDateFormat("h:mm a", Locale.US).format(Date())
            return ReflexResult(true, if (hi || norm.contains("kya")) "अभी $timeStr बज रहे हैं।" else "It's $timeStr right now.", "fact_time")
        }

        if (norm.contains("what date") || norm.contains("today's date") || norm.contains("todays date") ||
            norm.contains("what day is it") || norm == "date" ||
            norm.contains("aaj ki tarikh") || raw.contains("आज की तारीख") || raw.contains("आज कौन सा दिन")
        ) {
            val dateStr = SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date())
            return ReflexResult(true, if (hi || norm.contains("tarikh")) "आज $dateStr है।" else "Today is $dateStr.", "fact_date")
        }

        // Only answer battery % when not asking for "battery settings" / "battery panel"
        if ((norm.contains("battery") || raw.contains("बैटरी")) &&
            !norm.contains("settings") && !norm.contains("panel") && !norm.contains("saver")
        ) {
            val state = SystemSettingsHub.getDeviceState(context)
            val reply = if (state.batteryPercent < 0) {
                if (hi) "अभी बैटरी की जानकारी नहीं मिल पाई।" else "I couldn't read the battery level right now."
            } else if (hi) {
                val chargeNote = if (state.isCharging) " और चार्ज हो रही है" else ""
                "बैटरी ${state.batteryPercent}% है$chargeNote।"
            } else {
                val chargeNote = if (state.isCharging) " and charging" else ""
                "Your battery is at ${state.batteryPercent}%$chargeNote."
            }
            return ReflexResult(true, reply, "fact_battery")
        }

        // Answer Wi-Fi / internet status questions without hijacking into Wi-Fi settings panel!
        if (norm in setOf("is wifi connected", "wifi status", "is wi-fi connected", "internet status", "network status", "am i online")) {
            val state = SystemSettingsHub.getDeviceState(context)
            val reply = when {
                state.wifiConnected -> "Yes — Wi-Fi is connected and online."
                state.networkConnected -> "Wi-Fi is off, and mobile data is connected."
                else -> "You're currently offline."
            }
            return ReflexResult(true, reply, "fact_network")
        }

        if (norm.contains("are you connected") || norm.contains("connection status") ||
            norm == "status" || norm.contains("current mode") || raw.contains("कनेक्ट है")
        ) {
            val connected = McpState.agentConnected.value
            val modeName = when (McpState.mode.value) {
                AgentMode.ACT -> "Act"
                AgentMode.GUIDE -> "Guide"
                AgentMode.PAUSE -> "Pause"
            }
            val reply = if (hi) {
                val connText = if (connected) "AntiGem जुड़ा हुआ है" else "AntiGem अभी जुड़ा नहीं है"
                "$connText, और मैं $modeName मोड में हूँ।"
            } else {
                val connText = if (connected) "AntiGem is connected" else "AntiGem isn't connected yet"
                "$connText, and I'm in $modeName mode."
            }
            return ReflexResult(true, reply, "fact_status")
        }

        return null
    }

    private fun pick(vararg options: String): String =
        options[(replyCounter.getAndIncrement() and Int.MAX_VALUE) % options.size]

    private fun normalize(input: String): String =
        input.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")
}
