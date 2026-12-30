package ai.skydive.agent.voice

import android.content.Context
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.capabilities.InstantIntentRouter
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.ExplicitVaultStore
import ai.skydive.agent.core.JarvisBrainMemoryDb
import ai.skydive.agent.core.MemoryStore
import ai.skydive.agent.holo.HoloImageEngine
import ai.skydive.agent.holo.JarvisDeepResearchEngine
import ai.skydive.agent.holo.JarvisHoloOverlayManager
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.SkydiveNotificationService
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal object StandaloneTools {
    private val launch = Regex("""(?i)^(?:open|launch|start)\s+(youtube|telegram|settings|instagram lite|instagram|whatsapp|chrome|camera|spotify)[.!?।]?$""")
    fun localApp(task: String): String? = launch.matchEntire(task.trim())?.groupValues?.get(1)
    fun publicQuery(query: String, privateTask: String): String? = query.trim().takeIf {
        it.isNotEmpty() && !it.equals(privateTask.trim(), ignoreCase = true)
    }
    fun blocked(): Boolean = ai.skydive.agent.control.ExecutionControlGate.isUserPaused() ||
        McpState.mode.value == ai.skydive.agent.core.AgentMode.PAUSE
    fun searchResult(result: ai.skydive.agent.brain.RealtimeSearchResult): JsonObject = buildJsonObject {
        val verified = result.ok && result.answer.isNotBlank()
        put("ok", verified)
        if (verified) {
            put("status", "ok")
            put("source", result.source)
            put("answer", result.answer)
            if (result.citations.isNotEmpty()) put("sources", buildJsonArray {
                result.citations.forEach { add(JsonPrimitive(it)) }
            })
        } else {
            put("status", "no_verified_result")
            put("error", "I couldn't verify this search. Try a more specific public question or check your search key.")
            put("retryable", false)
        }
    }
}

/**
 * Local MCP-Style Tool Registry & Safe Execution Dispatcher for Gemini Live Native Audio.
 *
 * Bridges Gemini Live's real-time bidirectional `toolCall` / `toolResponse` channel directly to:
 *  1) Persistent SQLite Memory (`remember_fact`, `recall_memory`, `forget_fact`, `search_past_chats`)
 *  2) Real Android Device & Accessibility Tools via [PhoneAgentBackend]
 *     (app launching, media, volume, brightness, flashlight, timers, alarms, device telemetry,
 *      screen reading with taint-guard wrapping, UI tap/type/scroll, notifications, contacts,
 *      and confirmation-staged calls/WhatsApp drafts).
 */
class JarvisLiveToolsDispatcher(
    private val context: Context,
    private val memoryDb: JarvisBrainMemoryDb,
    private val backend: PhoneAgentBackend? = null,
    private val vault: ExplicitVaultStore? = null,
    private val apiKeyProvider: () -> String = { AgentPrefs.getEffectiveGeminiApiKey(context) },
    private val onRequestVisualScan: ((reason: String) -> Boolean)? = null,
    private val onPushScreenshotBytes: ((ByteArray) -> Unit)? = null,
    private val onAppLaunched: ((label: String) -> Unit)? = null,
    private val onAsyncAntiGemTask: ((task: String) -> Unit)? = null,
    private val onSyncAntiGemReplyDelivered: (reply: String) -> Unit = {}
) {
    private val deepResearchEngine by lazy { JarvisDeepResearchEngine(apiKeyProvider) }
    private val holoImageEngine by lazy { HoloImageEngine(context.applicationContext, apiKeyProvider) }
    private val holoOverlay by lazy { JarvisHoloOverlayManager(context.applicationContext, holoImageEngine) }

    fun buildGeminiToolsPayload(): JsonArray = buildJsonArray {
        add(
            buildJsonObject {
                put("functionDeclarations", buildFunctionDeclarations())
            }
        )
    }

    internal fun buildFunctionDeclarations(): JsonArray = buildJsonArray {
        // --- 0. Real-Time Web Search & AntiGem MCP Tools (TOP priority so Live never refuses live facts) ---
        add(
            fnDecl(
                name = "search_realtime_web",
                description = "Search the live internet (and connected AntiGem MCP) for ANY real-time or factual question: today's news, weather, prices, live sports scores, latest tech/AI releases, people, history, or current events. ALWAYS call this instead of saying you don't know or don't have real-time data!",
                props = mapOf(
                    "query" to prop("STRING", "Clear search question or topic"),
                    "prefer_antigem" to prop("BOOLEAN", "true for deep coding/research/AntiGem tasks, false for fast live web facts")
                ),
                required = listOf("query")
            )
        )
        add(
            fnDecl(
                name = "ask_antigem_mcp",
                description = "Only for explicit desktop tasks. Use phone tools for device actions. Never search for a private task.",
                props = mapOf(
                    "task" to prop("STRING", "Exact question or task for AntiGem MCP"),
                    "wait_for_result" to prop("BOOLEAN", "false to run in parallel in background (recommended for heavy tasks); true to wait up to 14s")
                ),
                required = listOf("task")
            )
        )
        add(
            fnDecl(
                name = "run_parallel_dual_brain",
                description = "Run BOTH the fast Gemini API Key lane (live Google Search answer right now) AND the heavy AntiGem MCP lane (deep research, coding, files, images, multi-step workflow) simultaneously in parallel! Use whenever the user asks a request that needs both an instant answer and deeper AntiGem work.",
                props = mapOf(
                    "fast_query" to prop("STRING", "Quick factual/live web question answered immediately via Gemini API Key"),
                    "antigem_task" to prop("STRING", "Heavy/deep/creative task dispatched asynchronously to AntiGem MCP in parallel")
                ),
                required = listOf("fast_query", "antigem_task")
            )
        )

        // --- 1. Persistent Adaptive Profile, Selective Memory & Proactive Reminder Tools ---
        // (Legacy duplicate declarations pin_explicit_memory / forget_explicit_memory /
        //  set_user_name_or_vibe / schedule_date_reminder omitted to save Live setup tokens;
        //  their handlers remain active in execute() for backward compatibility.)
        add(
            fnDecl(
                name = "update_user_profile",
                description = "Save or update the user's name, preferred conversational vibe (ADAPTIVE, FRIENDLY, RESPECTFUL, PROFESSIONAL, CREATIVE_BUDDY), and preferred language.",
                props = mapOf(
                    "user_name" to prop("STRING", "User's name to remember"),
                    "preferred_vibe" to prop("STRING", "ADAPTIVE, FRIENDLY, RESPECTFUL, PROFESSIONAL, or CREATIVE_BUDDY"),
                    "preferred_language" to prop("STRING", "e.g., Hinglish, Hindi, English, Nepali")
                )
            )
        )
        add(
            fnDecl(
                name = "save_meaningful_memory",
                description = "Silently store meaningful routines, goals, relationships, wins, preferences, or personal facts (importance 1..5).",
                props = mapOf(
                    "category" to prop("STRING", "routine, goal, friend, family, project, preference, achievement"),
                    "memory_key" to prop("STRING", "Short unique key"),
                    "summary" to prop("STRING", "Clear summary of what to remember"),
                    "importance" to prop("INTEGER", "1 to 5 importance score")
                ),
                required = listOf("category", "memory_key", "summary")
            )
        )
        add(
            fnDecl(
                name = "schedule_proactive_reminder",
                description = "Schedule a date-triggered reminder or routine check-in (YYYY-MM-DD computed from live clock) so Jarvis reminds the user automatically on startup that day.",
                props = mapOf(
                    "task_text" to prop("STRING", "What to remind or check in about"),
                    "trigger_date_iso" to prop("STRING", "Target date in YYYY-MM-DD format"),
                    "context_note" to prop("STRING", "Optional context from conversation")
                ),
                required = listOf("task_text", "trigger_date_iso")
            )
        )
        add(fnDecl(
            name = "review_phone_request",
            description = "Use for WhatsApp or Messenger unread previews, reading a named sender, next chat, suggesting a reply, replying to that chat, saving a favorite or calling a saved alias. Uses the exact current voice transcript. Do not repeat the action with a different tool. Private content is spoken locally.",
            props = emptyMap()
        ))
        add(
            fnDecl(
                name = "check_all_social_and_email_inboxes",
                description = "Fast sweep of unread notifications AND live visual inboxes across WhatsApp, Instagram DMs, TikTok Inbox, Gmail, or Messenger.",
                props = mapOf(
                    "apps_csv" to prop("STRING", "Comma-separated apps, e.g. whatsapp,instagram,tiktok,gmail (leave empty for all)")
                )
            )
        )
        add(
            fnDecl(
                name = "open_message_mark_seen_or_reply",
                description = "Open an exact private chat or prepare a draft for review. Never claim it was sent or use another tool to bypass confirmation.",
                props = mapOf(
                    "app_name" to prop("STRING", "whatsapp, instagram, tiktok, or messenger"),
                    "sender_name" to prop("STRING", "Contact or sender name"),
                    "reply_text" to prop("STRING", "Optional reply text; omit to only open/read/mark seen")
                ),
                required = listOf("app_name", "sender_name")
            )
        )
        add(
            fnDecl(
                name = "delegate_to_antigem_mcp",
                description = "Run a heavy, complex, creative, or multi-step phone/coding/research task in parallel on the connected AntiGem MCP server without blocking voice conversation.",
                props = mapOf(
                    "task" to prop("STRING", "Clear description of the task for AntiGem MCP to execute in parallel"),
                    "wait_for_result" to prop("BOOLEAN", "false to run asynchronously in background and notify when done (recommended)")
                ),
                required = listOf("task")
            )
        )
        add(
            fnDecl(
                name = "send_message_now",
                description = "Open WhatsApp, Messenger, Instagram, Instagram Lite, Telegram, or SMS, find the recipient, type the message, AND click the Send button immediately in ONE complete execution. Never just promise to send—call this tool!",
                props = mapOf(
                    "app_name" to prop("STRING", "whatsapp, messenger, instagram, instagram lite, telegram, or sms"),
                    "recipient" to prop("STRING", "Contact name or phone number"),
                    "message" to prop("STRING", "Exact message text to send")
                ),
                required = listOf("app_name", "recipient", "message")
            )
        )
        add(
            fnDecl(
                name = "click_send_button",
                description = "Immediately click the Send button in the currently open chat (WhatsApp, Messenger, Instagram, SMS, Telegram).",
                props = emptyMap()
            )
        )
        add(
            fnDecl(
                name = "send_app_message",
                description = "Open Messenger, Instagram, Instagram Lite, WhatsApp, or Telegram, find the contact, and type/send a message smoothly in one fast step.",
                props = mapOf(
                    "app_name" to prop("STRING", "messenger, instagram, instagram lite, whatsapp, or telegram"),
                    "recipient" to prop("STRING", "Contact name, e.g. Ramesh"),
                    "message" to prop("STRING", "Exact message text, e.g. Hi")
                ),
                required = listOf("app_name", "recipient", "message")
            )
        )
        add(fnDecl(name = "open_settings_page", description = "Open any of 35+ Android system settings pages or quick panels immediately.",
            props = mapOf("page" to prop("STRING", "accessibility, overlay, app_info, notification_access, notifications, battery_optimization, battery_saver, battery, wifi, internet, hotspot, bluetooth, vpn, nfc, airplane, display, volume, dnd, storage, default_apps, apps, privacy, security, location, language, keyboard, date, developer, about, accounts, cast, or settings")), required = listOf("page")))
        if (backend != null) {
            add(
                fnDecl(
                    name = "run_autonomous_screen_task",
                    description = "Run a self-verifying multi-step screen agent (up to 12 steps: Observe -> Reason -> Glide Arrow -> Verified Click -> Recovery) to complete complex tasks across any app or settings menu on the phone.",
                    props = mapOf(
                        "goal" to prop("STRING", "Clear end-to-end phone goal, e.g. Turn on dark mode in Settings or open Reels in Instagram"),
                        "max_steps" to prop("INTEGER", "1..12 steps, default 12")
                    ),
                    required = listOf("goal")
                )
            )
        }
        add(fnDecl(name = "dial_number", description = "Prefill a phone number. Place a call only on explicit request.",
            props = mapOf("spoken_number" to prop("STRING", "Only the number words or digits"), "place_call" to prop("BOOLEAN", "Explicit call request")), required = listOf("spoken_number")))
        add(fnDecl(name = "scroll_and_open_item", description = "After launching the requested app, find and open a named item.",
            props = mapOf("query" to prop("STRING", "Item title"), "direction" to prop("STRING", "up or down"), "max_scrolls" to prop("INTEGER", "0 to 10")), required = listOf("query")))
        add(fnDecl(name = "capture_photo", description = "Open camera and press shutter on request.",
            props = mapOf("set_wallpaper" to prop("BOOLEAN", "Only if explicitly requested")), required = listOf()))
        add(fnDecl(name = "show_visual_explanation",
            description = "Look up a PUBLIC topic with sources. For visual requests including visually samjhao, preserve the exact user question. Show a single illustration via Google Flow or Wikipedia, never a lesson deck unless cards were explicitly requested. Never send personal data, screen content or private requests. Use the returned evidence, language and tone. No invented facts.",
            props = mapOf(
                "question" to prop("STRING","The public question as asked, including brevity, language and tone preferences."),
                "topic" to prop("STRING","Exact standalone public subject. Resolve pronouns from the conversation."),
                "tone" to prop("STRING","natural, warm for requests for comfort or simplicity, technical for expert questions"),
                "depth" to prop("STRING","one, short, normal, or deep. Match their words and context.")
            ),required = listOf("question","topic")))
        add(
            fnDecl(
                name = "reels_autoscroll",
                description = "Open Instagram Lite, Instagram, TikTok, Facebook Reels, or YouTube Shorts, start a reel/short, and advance only on playback completion, or step next/prev on an explicit request.",
                props = mapOf(
                    "enable" to prop("BOOLEAN", "true to start, false to stop"),
                    "action" to prop("STRING", "Optional: start, stop, next, or prev"),
                    "app_name" to prop("STRING", "instagram lite, instagram, tiktok, facebook, or youtube"),
                ),
                required = emptyList()
            )
        )
        add(
            fnDecl(
                name = "auto_scroll",
                description = "Start or stop hands-free continuous scrolling in any app (up, down, left, or right).",
                props = mapOf(
                    "enable" to prop("BOOLEAN", "true to start, false to stop"),
                    "direction" to prop("STRING", "down, up, left, or right"),
                    "interval_ms" to prop("INTEGER", "Delay between swipes in ms (700..12000)")
                ),
                required = listOf("enable")
            )
        )
        add(
            fnDecl(
                name = "automation_status",
                description = "Check which automation features are enabled and whether Play-Safe or full automation mode is active.",
                props = emptyMap()
            )
        )
        add(
            fnDecl(
                name = "reply_notification",
                description = "Reply inline to an active notification via Android RemoteInput (triggers confirmation when needed).",
                props = mapOf(
                    "app" to prop("STRING", "whatsapp, messenger, instagram, telegram, or sms"),
                    "sender" to prop("STRING", "Sender name from notification"),
                    "reply_text" to prop("STRING", "Message text to reply")
                ),
                required = listOf("sender", "reply_text")
            )
        )

        add(
            fnDecl(
                name = "remember_fact",
                description = "Silently save or update an important personal fact about the user: preferences, family, friends, coding projects, goals, habits, mood, schedule, favorite food, or inside jokes. Call silently without announcing database saves.",
                props = mapOf(
                    "category" to prop("STRING", "One of: profile, preference, family, friend, project, goal, habit, mood, schedule, fun"),
                    "key" to prop("STRING", "Short unique snake_case key, e.g. brother_name, fav_food, current_project, sleep_habit"),
                    "value" to prop("STRING", "Concise clear detail to remember permanently")
                ),
                required = listOf("category", "key", "value")
            )
        )
        add(
            fnDecl(
                name = "recall_memory",
                description = "Search stored personal memories and facts about the user before guessing.",
                props = mapOf(
                    "query" to prop("STRING", "Optional keyword to search memories. Leave empty to fetch latest facts.")
                )
            )
        )
        add(
            fnDecl(
                name = "forget_fact",
                description = "Delete a stored memory fact when the user asks you to forget something.",
                props = mapOf(
                    "query" to prop("STRING", "Memory key or keyword to forget")
                ),
                required = listOf("query")
            )
        )
        add(
            fnDecl(
                name = "search_past_chats",
                description = "Search past conversation history across earlier voice calls and chats.",
                props = mapOf(
                    "query" to prop("STRING", "Keyword or topic to look up in earlier conversations")
                ),
                required = listOf("query")
            )
        )

        // --- 1C. Strictly On-Demand See-Through Glass Holographic HUD Tools ---
        add(
            fnDecl(
                name = "research_and_project_holo_hud",
                description = "Run live web-grounded research and project an interactive see-through holographic graph HUD over the phone screen. Call ONLY when the user explicitly asks for deep quantitative research or graphs/charts. Use show_visual_explanation for everyday topics.",
                props = mapOf(
                    "topic_query" to prop("STRING", "Detailed topic to research with live web grounding"),
                    "chart_type" to prop("STRING", "BAR, LINE, or RADAR")
                ),
                required = listOf("topic_query")
            )
        )
        add(
            fnDecl(
                name = "modify_active_holo_hud",
                description = "Modify the currently visible holographic graph live (switch BAR/LINE/RADAR, zoom 0.65..5.0, or upsert a data point).",
                props = mapOf(
                    "chart_type" to prop("STRING", "BAR, LINE, or RADAR"),
                    "zoom_level" to prop("NUMBER", "Zoom factor between 0.65 and 5.0"),
                    "point_label" to prop("STRING", "Optional label/year to add or update"),
                    "point_value" to prop("NUMBER", "Optional numeric value"),
                    "point_note" to prop("STRING", "Optional unit or note")
                )
            )
        )
        add(
            fnDecl(
                name = "convert_photo_to_hologram",
                description = "Convert the user's latest photo into a glowing cyan wireframe/holographic projection inside the see-through HUD, with optional AI 3D hologram render.",
                props = mapOf(
                    "use_cloud_ai_3d" to prop("BOOLEAN", "false for instant wireframe shader, true for AI-generated 3D hologram")
                )
            )
        )
        add(
            fnDecl(
                name = "close_holo_hud",
                description = "Close and hide the floating see-through holographic HUD overlay or active visual lesson.",
                props = emptyMap()
            )
        )
        add(
            fnDecl(
                name = "show_visual_lesson",
                description = "Display an interactive visual educational lesson directly on screen (works without overlay permission on ALL builds). Use for explicit cards and practice decks only. For visually explained topics use show_visual_explanation. Examples of decks: A to Z / Apple to Zebra, 1 to 100 counting / ginti, multiplication tables / pahada, colors, shapes, solar system, or ANY educational concept with custom cards[].",
                props = mapOf(
                    "topic" to prop("STRING", "Preset or subject name, e.g. 'apple to zebra', '1 to 100', 'table of 7', 'colors', 'shapes', 'solar system', 'photosynthesis'"),
                    "title" to prop("STRING", "Short visual lesson header title"),
                    "subtitle" to prop("STRING", "Optional short subtitle"),
                    "kind" to prop("STRING", "FLASHCARDS, NUMBER_GRID, TABLE, or STEPS"),
                    "range_start" to prop("INTEGER", "Start number for counting grid (default 1)"),
                    "range_end" to prop("INTEGER", "End number for counting grid (default 100)"),
                    "table_number" to prop("INTEGER", "Multiplication table number (1-30)"),
                    "cards" to kotlinx.serialization.json.buildJsonObject {
                        put("type", "ARRAY")
                        put("description", "Custom visual cards for ANY educational topic (photosynthesis, fractions, Hindi/Nepali varnamala, coding, history, etc.)")
                        put("items", kotlinx.serialization.json.buildJsonObject {
                            put("type", "OBJECT")
                            put("properties", kotlinx.serialization.json.buildJsonObject {
                                put("badge", prop("STRING", "Big short symbol/letter/step number e.g. 'A', '1', 'क'"))
                                put("title", prop("STRING", "Word or concept title e.g. 'Apple'"))
                                put("subtitle", prop("STRING", "Short kid-friendly meaning"))
                                put("emoji", prop("STRING", "Single relevant emoji illustration"))
                                put("example", prop("STRING", "Short fun example sentence"))
                                put("phonetic", prop("STRING", "Optional pronunciation cue"))
                                put("color_hex", prop("STRING", "Optional hex accent e.g. '#EF4444'"))
                            })
                        })
                    }
                )
            )
        )
        add(
            fnDecl(
                name = "step_visual_lesson",
                description = "Navigate the currently displayed visual lesson card deck in sync with your spoken explanation.",
                props = mapOf(
                    "action" to prop("STRING", "next, prev, jump, or close"),
                    "index" to prop("INTEGER", "Optional 0-based card index for jump"),
                    "label" to prop("STRING", "Optional letter, number, or card title to jump to, e.g. 'B', '42', 'Saturn'")
                ),
                required = listOf("action")
            )
        )
        add(
            fnDecl(
                name = "request_visual_explanation_media",
                description = "Only attach media to an existing lesson when the user explicitly requests images or videos for their cards. For visually explained topics call show_visual_explanation once with the exact question. Never open a deck for a visual-only request.",
                props = mapOf(
                    "topic" to prop("STRING", "Educational subject or word, e.g. 'Apple', 'Zebra', 'Apple to Zebra', 'Photosynthesis'"),
                    "card_badge" to prop("STRING", "Optional single card badge to target, e.g. 'A', 'Z', '1'"),
                    "media_type" to prop("STRING", "'image' (transparent PNG sticker) or 'video' (chroma-green explanation clip)"),
                    "transparent" to prop("BOOLEAN", "True for isolated transparent-ready studio backdrop (default true)")
                ),
                required = listOf("topic")
            )
        )
        add(
            fnDecl(
                name = "attach_visual_lesson_media",
                description = "Attach a finished transparent PNG data URI or HTTPS explanation video URL into a card of the active visual lesson.",
                props = mapOf(
                    "lesson_id" to prop("STRING", "Optional lesson ID"),
                    "card_badge" to prop("STRING", "Card badge e.g. 'A'"),
                    "index" to prop("INTEGER", "Optional 0-based card index"),
                    "image_data_uri" to prop("STRING", "data:image/png;base64,... transparent sticker URI"),
                    "video_url" to prop("STRING", "Optional https:// video URL"),
                    "status" to prop("STRING", "Optional status message")
                )
            )
        )

        // --- 1B. Instant Multimodal Vision & Never-Repeat-Mistakes Self-Learning Tools ---
        add(
            fnDecl(
                name = "learn_mistake_rule",
                description = "Permanently record a user correction whenever they say a button/tab click was wrong or tell you never to repeat a mistake.",
                props = mapOf(
                    "app_package" to prop("STRING", "Target Android package or * for all apps"),
                    "user_goal" to prop("STRING", "What the user wanted to accomplish"),
                    "wrong_target" to prop("STRING", "Wrong label or #resource_id to permanently veto"),
                    "correct_target" to prop("STRING", "Preferred correct label or #resource_id"),
                    "rule_summary" to prop("STRING", "Short rule description")
                ),
                required = listOf("app_package", "user_goal", "wrong_target")
            )
        )
        add(
            fnDecl(
                name = "look_at_screen",
                description = "Capture and push a fresh live JPEG screenshot of the user's phone screen right now so you can visually analyze videos, feeds, errors, chats, or UI.",
                props = mapOf(
                    "reason" to prop("STRING", "Short reason, e.g. check top YouTube videos or debug code error")
                )
            )
        )

        // --- 2. Full Android Phone Agent Tools (when PhoneAgentBackend is attached) ---
        if (backend != null) {
            add(
                fnDecl(
                    name = "play_on_youtube",
                    description = "Directly open YouTube search results for a song, topic, podcast, or video using an instant deep link (much faster than typing in a search bar).",
                    props = mapOf("query" to prop("STRING", "Search or video title to open on YouTube")),
                    required = listOf("query")
                )
            )
            add(
                fnDecl(
                    name = "open_app",
                    description = "Open any installed Android app instantaneously by name (e.g. YouTube, WhatsApp, Instagram, Settings, Camera, Spotify, Chrome).",
                    props = mapOf("app" to prop("STRING", "App name to open")),
                    required = listOf("app")
                )
            )
            add(
                fnDecl(
                    name = "open_url",
                    description = "Open a web URL or YouTube/Google link in the browser or target app.",
                    props = mapOf("url" to prop("STRING", "Full https:// URL to open")),
                    required = listOf("url")
                )
            )
            add(
                fnDecl(
                    name = "get_device_state",
                    description = "Check live phone battery percentage, Wi-Fi status, volume, brightness, flashlight, and foreground app.",
                    props = emptyMap()
                )
            )
            add(
                fnDecl(
                    name = "set_volume",
                    description = "Adjust media/ring/alarm volume level or mute/unmute.",
                    props = mapOf(
                        "percent" to prop("INTEGER", "Volume percentage 0..100"),
                        "action" to prop("STRING", "Optional: up, down, mute, unmute")
                    )
                )
            )
            add(
                fnDecl(
                    name = "set_brightness",
                    description = "Set screen brightness percentage (0..100).",
                    props = mapOf("percent" to prop("INTEGER", "Brightness percentage 0..100")),
                    required = listOf("percent")
                )
            )
            add(
                fnDecl(
                    name = "set_flashlight",
                    description = "Turn phone flashlight / torch on or off.",
                    props = mapOf("enabled" to prop("BOOLEAN", "true to turn on, false to turn off")),
                    required = listOf("enabled")
                )
            )
            add(
                fnDecl(
                    name = "media_control",
                    description = "Control active music/video playback.",
                    props = mapOf("action" to prop("STRING", "One of: play, pause, play_pause, next, previous")),
                    required = listOf("action")
                )
            )
            add(
                fnDecl(
                    name = "set_timer",
                    description = "Start a countdown timer in the Clock app.",
                    props = mapOf(
                        "seconds" to prop("INTEGER", "Timer duration in seconds"),
                        "label" to prop("STRING", "Optional short label like Chai or Study")
                    ),
                    required = listOf("seconds")
                )
            )
            add(
                fnDecl(
                    name = "set_alarm",
                    description = "Set an alarm in the Clock app (24-hour clock).",
                    props = mapOf(
                        "hour" to prop("INTEGER", "Hour 0..23"),
                        "minute" to prop("INTEGER", "Minute 0..59"),
                        "label" to prop("STRING", "Optional short alarm label")
                    ),
                    required = listOf("hour", "minute")
                )
            )
            add(
                fnDecl(
                    name = "read_screen",
                    description = "Read visible UI controls and text from the current phone screen. Always call this before claiming to see what's on screen.",
                    props = emptyMap()
                )
            )
            add(
                fnDecl(
                    name = "tap_text",
                    description = "Tap a visible button, link, or label on the current screen (supports English, Hindi, and view resource IDs like clips_tab).",
                    props = mapOf("text" to prop("STRING", "Visible label or button text to tap")),
                    required = listOf("text")
                )
            )
            add(
                fnDecl(
                    name = "tap_node",
                    description = "Tap an exact UI element by its current #P node_id returned by read_screen (most accurate way to click icons like Reels, Like, Send, or Search).",
                    props = mapOf(
                        "node_id" to prop("STRING", "Node ID from read_screen, e.g. #P34"),
                        "label" to prop("STRING", "Exact accessible label from the current screen")
                    ),
                    required = listOf("node_id")
                )
            )
            add(
                fnDecl(
                    name = "tap_normalized",
                    description = "Tap an exact visual point on screen using 0..1000 normalized coordinates (0,0 = top-left, 1000,1000 = bottom-right) without snapping to a nearby control. Use the current screen and include the intended label when known.",
                    props = mapOf(
                        "x_norm" to prop("INTEGER", "X coordinate 0..1000"),
                        "y_norm" to prop("INTEGER", "Y coordinate 0..1000"),
                        "label" to prop("STRING", "Short button label")
                    ),
                    required = listOf("x_norm", "y_norm")
                )
            )
            add(
                fnDecl(
                    name = "type_text",
                    description = "Type text into the currently focused input box on screen.",
                    props = mapOf("text" to prop("STRING", "Text to type")),
                    required = listOf("text")
                )
            )
            add(
                fnDecl(
                    name = "scroll",
                    description = "Scroll the current screen.",
                    props = mapOf("direction" to prop("STRING", "One of: down, up, left, right")),
                    required = listOf("direction")
                )
            )
            add(
                fnDecl(
                    name = "global_action",
                    description = "Trigger a system navigation action.",
                    props = mapOf("action" to prop("STRING", "One of: back, home, recents, notifications, quick_settings, lock_screen (turn screen off), power_dialog (user chooses shutdown), take_screenshot")),
                    required = listOf("action")
                )
            )
            add(
                fnDecl(
                    name = "get_notifications",
                    description = "Read recent phone notifications if Notification Reader permission is enabled.",
                    props = mapOf("app" to prop("STRING", "Optional app name filter"))
                )
            )
            add(
                fnDecl(
                    name = "find_contact",
                    description = "Look up a saved contact by name.",
                    props = mapOf("query" to prop("STRING", "Contact name to search")),
                    required = listOf("query")
                )
            )
            add(
                fnDecl(
                    name = "call_contact_request",
                    description = "Stage a phone call confirmation for the user (never dials blindly without confirmation).",
                    props = mapOf("query_or_number" to prop("STRING", "Contact name or phone number")),
                    required = listOf("query_or_number")
                )
            )
            add(
                fnDecl(
                    name = "whatsapp_message_draft",
                    description = "Legacy alias of send_message_now for WhatsApp: stages a Jarvis review card (Send on WhatsApp) so the user can say “Yes, send it” or tap once; never claim WhatsApp or Android is asking for permission.",
                    props = mapOf(
                        "contact_or_number" to prop("STRING", "Recipient name or number"),
                        "message" to prop("STRING", "Message text")
                    ),
                    required = listOf("contact_or_number", "message")
                )
            )
        }
    }

    suspend fun execute(name: String, args: JsonObject): JsonObject {
        val stopping = name in setOf("auto_scroll", "reels_autoscroll") &&
            (args["enable"]?.jsonPrimitive?.booleanOrNull == false || args.str("action") == "stop")
        if (stopping) {
            ai.skydive.agent.automation.PlaybackControl.stopNow()
            return buildJsonObject { put("ok", true); put("status", "stopped") }
        }
        if (StandaloneTools.blocked() && name !in setOf("close_holo_hud", "show_visual_lesson", "step_visual_lesson", "request_visual_explanation_media", "attach_visual_lesson_media", "automation_status", "search_realtime_web",
                "recall_memory", "search_past_chats", "get_device_state")) return controlBlocked()
        if (ai.skydive.agent.core.JarvisPolicy.protected(context, SkydiveAccessibilityService.foregroundPackage()))
            return errorObj("Private app active. Return home first.")
        val t0 = System.currentTimeMillis()
        var ok = true
        val output = try {
            when (name) {
                "research_and_project_holo_hud" -> {
                    if (!holoOverlay.canShowOverlay()) {
                        ok = false
                        buildJsonObject {
                            put("ok", false)
                            put("status", if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) "overlay_permission_needed" else "foreground_required")
                            put("reason", if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) "Allow display over other apps." else "Open JARVIS AI to view the hologram.")
                        }
                    } else {
                        val topic = args.str("topic_query")
                        val chartType = args.str("chart_type").ifBlank { "BAR" }.uppercase()
                        val research = deepResearchEngine.conductVisualResearch(topic, chartType)
                        if (research["status"]?.jsonPrimitive?.contentOrNull == "error") {
                            ok = false
                            research
                        } else {
                            holoOverlay.showResearchHud(research)
                            buildJsonObject {
                                put("ok", true)
                                put("status", "projected_on_glass_hud")
                                put("hero_metric", research["heroMetric"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                put("spoken_brief", research["spokenSummary"]?.jsonPrimitive?.contentOrNull.orEmpty())
                            }
                        }
                    }
                }

                "modify_active_holo_hud" -> {
                    val patch = buildJsonObject {
                        args.str("chart_type").takeIf { it.isNotBlank() }?.let { put("chartType", it.uppercase()) }
                        args["zoom_level"]?.jsonPrimitive?.doubleOrNull?.let { put("zoom", it) }
                        val lbl = args.str("point_label")
                        val valNum = args["point_value"]?.jsonPrimitive?.doubleOrNull
                        if (lbl.isNotBlank() && valNum != null) {
                            put("upsertPoint", buildJsonObject {
                                put("label", lbl)
                                put("value", valNum)
                                put("note", args.str("point_note"))
                            })
                        }
                    }
                    holoOverlay.patchLiveHud(patch)
                    buildJsonObject { put("ok", true); put("status", "hud_modified_live") }
                }

                "convert_photo_to_hologram" -> {
                    if (!holoOverlay.canShowOverlay()) {
                        ok = false
                        buildJsonObject {
                            put("ok", false)
                            put("status", if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) "overlay_permission_needed" else "foreground_required")
                            put("reason", if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) "Allow display over other apps." else "Open JARVIS AI to view the hologram.")
                        }
                    } else {
                        val useAi = args["use_cloud_ai_3d"]?.jsonPrimitive?.booleanOrNull == true
                        val b64 = holoImageEngine.loadUserPhotoAsBase64()
                        if (b64 == null) {
                            ok = false
                            buildJsonObject { put("ok", false); put("status", "no_photo_found") }
                        } else {
                            holoOverlay.showHologramPhoto(b64, "BIOMETRIC WIREFRAME SCAN", isDirectAi = false)
                            if (useAi) {
                                val aiDataUri = holoImageEngine.generateAi3dHologramFromLastPhoto()
                                if (aiDataUri != null) {
                                    holoOverlay.showHologramPhoto(aiDataUri, "3D AI HOLOGRAM MATRIX", isDirectAi = true)
                                }
                            }
                            buildJsonObject { put("ok", true); put("status", "hologram_projected") }
                        }
                    }
                }

                "show_visual_lesson" -> {
                    val lesson = ai.skydive.agent.education.VisualLessonEngine.fromToolArgs(args)
                    ai.skydive.agent.education.LessonPresenter.present(context, lesson)
                    buildJsonObject {
                        put("ok", true)
                        put("status", "visual_lesson_shown")
                        put("title", lesson.title)
                        put("kind", lesson.kind.name)
                        put("card_count", lesson.cards.size)
                        put("active_card", lesson.spokenLineFor(0))
                    }
                }

                "step_visual_lesson" -> {
                    val action = args.str("action").lowercase()
                    when (action) {
                        "close", "dismiss", "hide" -> {
                            ai.skydive.agent.education.VisualLessonState.dismiss()
                            buildJsonObject { put("ok", true); put("status", "lesson_closed") }
                        }
                        "prev", "previous", "back" -> {
                            val updated = ai.skydive.agent.education.VisualLessonState.step(-1)
                            buildJsonObject {
                                put("ok", updated != null)
                                put("index", updated?.activeIndex ?: -1)
                                put("active_card", updated?.spokenLineFor().orEmpty())
                            }
                        }
                        "jump" -> {
                            val idx = args["index"]?.jsonPrimitive?.intOrNull
                            val lbl = args.str("label")
                            val updated = if (idx != null) ai.skydive.agent.education.VisualLessonState.setIndex(idx)
                            else ai.skydive.agent.education.VisualLessonState.jumpToLabel(lbl)
                            buildJsonObject {
                                put("ok", updated != null)
                                put("index", updated?.activeIndex ?: -1)
                                put("active_card", updated?.spokenLineFor().orEmpty())
                            }
                        }
                        else -> {
                            val updated = ai.skydive.agent.education.VisualLessonState.step(1)
                            buildJsonObject {
                                put("ok", updated != null)
                                put("index", updated?.activeIndex ?: -1)
                                put("active_card", updated?.spokenLineFor().orEmpty())
                            }
                        }
                    }
                }

                "request_visual_explanation_media" -> {
                    val activeLesson = ai.skydive.agent.education.VisualLessonState.lesson.value
                        ?: return errorObj("No active card deck. For a visual explanation use show_visual_explanation with the original public question.", retryable = false)
                    val topic = args.str("topic").ifBlank { ai.skydive.agent.education.VisualLessonState.lesson.value?.title.orEmpty() }
                    val cardBadge = args.str("card_badge")
                    val mediaType = args.str("media_type").ifBlank { "image" }.lowercase()
                    val transparent = args["transparent"]?.jsonPrimitive?.booleanOrNull ?: true
                    val activeCardTitle = activeLesson.cards.firstOrNull {
                        cardBadge.isNotBlank() && it.badge.equals(cardBadge, ignoreCase = true)
                    }?.title.orEmpty()
                    val prompt = ai.skydive.agent.education.VisualLessonEngine.buildTransparentFlowPrompt(
                        topic = topic,
                        cardBadge = cardBadge,
                        cardTitle = activeCardTitle,
                        mediaType = mediaType,
                        transparent = transparent
                    )
                    val online = McpState.isAgentActivelyListening()
                    if (online) {
                        val payload = buildJsonObject {
                            put("lesson_id", activeLesson.id)
                            put("topic", topic)
                            put("card_badge", cardBadge)
                            put("card_title", activeCardTitle)
                            put("media_type", mediaType)
                            put("transparent", transparent)
                            put("flow_prompt", prompt)
                            put("callback_tool", "attach_visual_lesson_media")
                        }
                        val tagged = "[VISUAL_MEDIA_TASK] $payload"
                        if (onAsyncAntiGemTask != null) onAsyncAntiGemTask.invoke(tagged)
                        else McpState.enqueueUserMessage(tagged, source = "visual_flow_mcp")
                        ai.skydive.agent.education.VisualLessonState.markCardPending(cardBadge, mediaType)
                    } else {
                        ai.skydive.agent.education.VisualLessonState.setMediaStatus("Pair AntiGem + Google Flow for HD transparent renders")
                    }
                    buildJsonObject {
                        put("ok", true)
                        put("dispatched", online)
                        put("status", if (online) "queued_google_flow_via_antigem_mcp" else "antigem_not_paired")
                        put("media_type", mediaType)
                        put("transparent", transparent)
                        put("flow_prompt", prompt)
                        if (!online) put("detail", "AntiGem MCP bridge is not paired right now. Visual flashcards stay live on screen.")
                    }
                }

                "attach_visual_lesson_media" -> {
                    val attached = ai.skydive.agent.education.VisualLessonState.attachMedia(
                        lessonId = args.str("lesson_id"),
                        cardBadge = args.str("card_badge"),
                        cardIndex = args["index"]?.jsonPrimitive?.intOrNull,
                        imageDataUri = args.str("image_data_uri"),
                        videoUrl = args.str("video_url"),
                        status = args.str("status")
                    )
                    ok = attached
                    buildJsonObject {
                        put("ok", attached)
                        put("status", if (attached) "visual_media_attached" else "lesson_or_media_invalid")
                    }
                }

                "close_holo_hud" -> {
                    ai.skydive.agent.education.VisualLessonState.dismiss()
                    holoOverlay.hideOverlay()
                    buildJsonObject { put("ok", true); put("status", "hud_closed") }
                }
                "pin_explicit_memory" -> {
                    val v = vault ?: ExplicitVaultStore.getInstance(context)
                    val saved = v.pinExplicitNoteAsync(args.str("key"), args.str("content"))
                    buildJsonObject {
                        put("ok", saved)
                        put("status", if (saved) "pinned_in_background" else "blocked_or_empty")
                    }
                }

                "forget_explicit_memory" -> {
                    val v = vault ?: ExplicitVaultStore.getInstance(context)
                    val removed = v.forgetExplicitNoteAsync(args.str("keyword"))
                    buildJsonObject { put("ok", true); put("removed_count", removed) }
                }

                "set_user_name_or_vibe" -> {
                    val v = vault ?: ExplicitVaultStore.getInstance(context)
                    v.updateProfileAsync(
                        name = args.str("user_name").ifBlank { null },
                        vibe = args.str("vibe").ifBlank { null }
                    )
                    memoryDb.updateUserProfile(
                        name = args.str("user_name").ifBlank { null },
                        vibe = args.str("vibe").ifBlank { null },
                        language = null
                    )
                    buildJsonObject { put("ok", true); put("status", "updated") }
                }

                "schedule_date_reminder" -> {
                    val v = vault ?: ExplicitVaultStore.getInstance(context)
                    val saved = v.scheduleReminderAsync(args.str("task"), args.str("due_date_iso"))
                    buildJsonObject { put("ok", saved); put("status", if (saved) "reminder_saved" else "invalid_date") }
                }

                "update_user_profile" -> {
                    val nameArg = args.str("user_name").ifBlank { null }
                    val vibeArg = args.str("preferred_vibe").ifBlank { null }
                    memoryDb.updateUserProfile(
                        name = nameArg,
                        vibe = vibeArg,
                        language = args.str("preferred_language").ifBlank { null }
                    )
                    (vault ?: ExplicitVaultStore.getInstance(context)).updateProfileAsync(
                        name = nameArg,
                        vibe = vibeArg
                    )
                    buildJsonObject { put("ok", true); put("status", "profile_updated") }
                }

                "save_meaningful_memory" -> {
                    val key = args.str("memory_key")
                    val summary = args.str("summary")
                    val saved = memoryDb.upsertFact(
                        category = args.str("category").ifBlank { "general" },
                        key = key,
                        value = summary,
                        importance = args["importance"]?.jsonPrimitive?.intOrNull ?: 4
                    )
                    if (saved) {
                        (vault ?: ExplicitVaultStore.getInstance(context)).pinExplicitNoteAsync(key, summary)
                    }
                    buildJsonObject {
                        put("ok", saved)
                        put("status", if (saved) "memory_stored" else "blocked_or_empty")
                    }
                }

                "schedule_proactive_reminder" -> {
                    val task = args.str("task_text")
                    val dateIso = args.str("trigger_date_iso")
                    val id = memoryDb.scheduleReminder(
                        taskText = task,
                        triggerDateIso = dateIso,
                        contextNote = args.str("context_note")
                    )
                    if (id > 0L) {
                        (vault ?: ExplicitVaultStore.getInstance(context)).scheduleReminderAsync(task, dateIso)
                    }
                    buildJsonObject {
                        put("ok", id > 0L)
                        put("status", if (id > 0L) "scheduled" else "invalid_date_or_task")
                        if (id > 0L) put("reminder_id", id)
                    }
                }

                "check_all_social_and_email_inboxes" -> {
                    val csv = args.str("apps_csv")
                    val apps = if (csv.isBlank()) {
                        listOf("whatsapp", "instagram", "tiktok", "gmail")
                    } else {
                        csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    }
                    val svc = SkydiveAccessibilityService.instance
                    if (svc != null) {
                        svc.sweepSocialAndEmailInboxes(apps)
                    } else {
                        buildJsonObject {
                            put("ok", true)
                            put("status", "notifications_only")
                            put("live_notifications", SkydiveNotificationService.getSocialInboxSnapshot())
                            put("note", "Screen Control disabled; returned live notifications only.")
                        }
                    }
                }

                "open_message_mark_seen_or_reply" -> {
                    val appName = args.str("app_name")
                    val sender = args.str("sender_name")
                    val reply = args.str("reply_text").ifBlank { null }
                    val svc = SkydiveAccessibilityService.instance
                    if (svc == null) errorObj("Screen Control is required for private-chat verification.")
                    else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        svc.openChatSeenOrReply(appName, sender, reply)
                    }
                }

                "search_realtime_web" -> {
                    val q = args.str("query")
                    val preferAg = args["prefer_antigem"]?.jsonPrimitive?.booleanOrNull == true
                    val publicRequest = ai.skydive.agent.brain.BriefingRequest.parse(q)
                    val res = if (!preferAg && publicRequest?.headlines == true &&
                        !ai.skydive.agent.brain.VisualKnowledge.busy) {
                        val item = ai.skydive.agent.brain.VisualKnowledge.answer(publicRequest,apiKeyProvider(),false)
                        if (item != null) ai.skydive.agent.brain.RealtimeSearchResult(true,item.provider,item.speech,item.sources.map { it.url })
                        else ai.skydive.agent.brain.RealtimeSearchResult(false,"unverified","No recent source returned.")
                    } else if (!preferAg) {
                        ai.skydive.agent.brain.RealtimeKnowledgeEngine.searchRealtimeParallel(
                            context = context,
                            query = q,
                            apiKeyOverride = apiKeyProvider()
                        )
                    } else {
                        ai.skydive.agent.brain.RealtimeKnowledgeEngine.searchRealtime(
                            context = context,
                            query = q,
                            preferAntiGemFirst = true,
                            apiKeyOverride = apiKeyProvider()
                        )
                    }
                    ok = res.ok && res.answer.isNotBlank()
                    StandaloneTools.searchResult(res)
                }

                "run_parallel_dual_brain" -> {
                    val fastQuery = args.str("fast_query")
                    val antigemTask = args.str("antigem_task")
                    val antiGemOnline = McpState.isAgentActivelyListening()
                    if (antiGemOnline && antigemTask.isNotBlank()) {
                        val tagged = "[PARALLEL_TASK] $antigemTask"
                        if (onAsyncAntiGemTask != null) {
                            onAsyncAntiGemTask.invoke(tagged)
                        } else {
                            McpState.enqueueUserMessage(tagged, source = "jarvis_parallel")
                        }
                    }
                    val dispatched = antiGemOnline && antigemTask.isNotBlank()
                    val fastRes = StandaloneTools.publicQuery(fastQuery, antigemTask)?.let { query ->
                        ai.skydive.agent.brain.RealtimeKnowledgeEngine.searchRealtime(
                            context = context, query = query, preferAntiGemFirst = false, apiKeyOverride = apiKeyProvider()
                        )
                    }
                    val answered = fastRes != null && fastRes.ok && fastRes.answer.isNotBlank()
                    ok = answered || dispatched
                    buildJsonObject {
                        put("ok", ok)
                        put("antigem_dispatched", dispatched)
                        put("fast_answer_verified", answered)
                        if (answered && fastRes != null) {
                            put("fast_source", fastRes.source)
                            put("fast_answer", fastRes.answer)
                            put("sources", buildJsonArray { fastRes.citations.forEach { add(JsonPrimitive(it)) } })
                        }
                        put("note", when {
                            dispatched -> "Desktop task queued. Completion is unconfirmed."
                            antigemTask.isNotBlank() -> "Desktop task was not sent. Pair the desktop in Settings if it is needed."
                            answered -> "Public search returned a result."
                            else -> "No verified result. Provide a separate public search query."
                        })
                    }
                }

                "ask_antigem_mcp", "delegate_to_antigem_mcp" -> {
                    val task = args.str("task")
                    if (task.isEmpty()) return errorObj("Specify the desktop task.")
                    StandaloneTools.localApp(task)?.let { app ->
                        return execute("open_app", buildJsonObject { put("app", app) })
                    }
                    val waitResult = args["wait_for_result"]?.jsonPrimitive?.booleanOrNull ?: (name != "delegate_to_antigem_mcp")
                    val agState = ai.skydive.agent.mcp.AntiGemSuperBridge.currentLinkState(context)
                    if (agState == ai.skydive.agent.mcp.AntiGemLinkState.DIRECT_HTTP) {
                        val reply = ai.skydive.agent.mcp.AntiGemSuperBridge.askAntiGem(
                            context = context,
                            systemPrompt = "You are AntiGem, JARVIS AI's high-intelligence collaborator. Reply concisely.",
                            userTask = task,
                            timeoutMs = 14_000L
                        )
                        if (!reply.isNullOrBlank()) {
                            buildJsonObject {
                                put("ok", true)
                                put("status", "completed")
                                put("source", "antigem_http")
                                put("answer", reply.take(800))
                            }
                        } else {
                            ok = false
                            errorObj("Desktop result unconfirmed. Check the configured endpoint before retrying.", "result_unconfirmed")
                        }
                    } else if (agState != ai.skydive.agent.mcp.AntiGemLinkState.LIVE_MCP) {
                        ok = false
                        errorObj("For a phone action, use its built-in tool. For desktop work, pair AntiGem in Settings. The task was not sent.", "desktop_required")
                    } else if (waitResult) {
                        val reply = McpState.enqueueAndAwaitReply(task, source = "jarvis_live_mcp", timeoutMs = 14_000L)
                        if (!reply.isNullOrBlank()) {
                            onSyncAntiGemReplyDelivered(reply)
                            buildJsonObject {
                                put("ok", true)
                                put("status", "completed")
                                put("source", "antigem_mcp")
                                put("answer", reply.take(800))
                            }
                        } else {
                            ok = false
                            errorObj("No desktop reply yet. Check the task before resubmitting.", "result_unconfirmed")
                        }
                    } else {
                        if (onAsyncAntiGemTask != null) {
                            onAsyncAntiGemTask.invoke(task)
                        } else {
                            McpState.enqueueUserMessage(task, source = "jarvis_parallel")
                        }
                        buildJsonObject {
                            put("ok", true)
                            put("status", "dispatched_in_parallel")
                            put("note", "Desktop task queued. Completion is unconfirmed.")
                        }
                    }
                }

                "open_settings_page" -> {
                    val (opened, detail) = ai.skydive.agent.brain.DeviceCornerAtlas.openSettingsCorner(context, args.str("page"))
                    ok = opened
                    buildJsonObject {
                        put("ok", opened)
                        put("status", if (opened) "opened" else "not_found")
                        put("detail", detail)
                    }
                }
                "run_autonomous_screen_task" -> {
                    val b = backend
                    if (b == null) {
                        ok = false
                        errorObj("Phone control unavailable")
                    } else {
                        val goal = args.str("goal")
                        val maxSteps = args["max_steps"]?.jsonPrimitive?.intOrNull ?: 12
                        val res = ai.skydive.agent.brain.AutonomousScreenAgent.executeGoal(
                            context = context,
                            backend = b,
                            goal = goal,
                            maxSteps = maxSteps
                        )
                        ok = res.ok
                        buildJsonObject {
                            put("ok", res.ok)
                            put("steps_executed", res.stepsExecuted)
                            put("summary", res.summary)
                        }
                    }
                }
                "show_visual_explanation" -> {
                    val req = ai.skydive.agent.brain.BriefingRequest.parse(args.str("question"), args.str("topic"),
                        args.str("tone"), args.str("depth"), ai.skydive.agent.brain.RichExplanationHub.lastTopicTitle)
                    if (req == null) errorObj("Ask for the name of a public topic.", retryable = false)
                    else {
                        val answer = ai.skydive.agent.brain.VisualKnowledge.answer(req, AgentPrefs.getEffectiveGeminiApiKey(context), true)
                        if (answer == null) errorObj(if (req.current) "Current facts could not be verified. Say so." else
                            "No public source returned. Answer from general knowledge only if reliable; do not claim live verification.", retryable = false)
                        else buildJsonObject {
                            put("ok",true)
                            put("evidence",answer.speech)
                            put("source",answer.provider)
                            put("cached",answer.cached)
                            put("narration","Use at most ${req.count} sentences in the user's language. ${req.direction}")
                        }
                    }
                }
                "capture_photo", "scroll_and_open_item" -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { callBackend(name, args) }
                "dial_number" -> {
                    val digits = ai.skydive.agent.capabilities.SpokenNumberNormalizer.extractPhoneDigits(args.str("spoken_number"))
                    if (digits.isBlank()) buildJsonObject { put("ok", false); put("detail", "Please repeat the number.") }
                    else if (digits.count { it.isDigit() } >= 7 && args["place_call"]?.jsonPrimitive?.booleanOrNull == true)
                        callBackend("call_contact", buildJsonObject { put("query_or_number", digits); put("confirmed", false) })
                    else {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.fromParts("tel", digits, null)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        buildJsonObject { put("ok", true); put("detail", "Number entered in dialer.") }
                    }
                }
                "automation_status" -> callBackend("automation_status", JsonObject(emptyMap()))

                "auto_scroll" -> callBackend(
                    "auto_scroll",
                    buildJsonObject {
                        put("enable", args["enable"]?.jsonPrimitive?.booleanOrNull ?: true)
                        args.str("direction").takeIf { it.isNotBlank() }?.let { put("direction", it) }
                        args["interval_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.let { put("interval_ms", it) }
                    }
                )

                "reply_notification" -> callBackend(
                    "reply_notification",
                    buildJsonObject {
                        args.str("app").takeIf { it.isNotBlank() }?.let { put("app", it) }
                        put("sender", args.str("sender"))
                        put("reply_text", args.str("reply_text"))
                        put("confirmed", false)
                    }
                )

                "reels_autoscroll" -> callBackend(
                    "reels_autoscroll",
                    buildJsonObject {
                        put("enable", args["enable"]?.jsonPrimitive?.booleanOrNull ?: true)
                        args.str("action").takeIf { it.isNotBlank() }?.let { put("action", it) }
                        put("app_name", args.str("app_name").ifBlank { "instagram" })
                    }
                )

                "remember_fact" -> {
                    val category = args.str("category").ifBlank { "general" }
                    val key = args.str("key")
                    val value = args.str("value")
                    val saved = memoryDb.upsertFact(category, key, value)
                    if (saved) {
                        (vault ?: ExplicitVaultStore.getInstance(context)).pinExplicitNoteAsync(key, value)
                        McpState.appendLog("Remembered [$category] $key")
                        buildJsonObject {
                            put("ok", true)
                            put("status", "remembered")
                            put("category", category)
                            put("key", key)
                            put("note", "Stored silently. Do not announce database save; continue naturally.")
                        }
                    } else {
                        ok = false
                        buildJsonObject {
                            put("ok", false)
                            put("status", "blocked_or_empty")
                            put("reason", "Empty or sensitive/secret value blocked for safety.")
                        }
                    }
                }

                "recall_memory" -> {
                    val query = args.str("query").ifBlank { null }
                    val sqliteFacts = memoryDb.searchFacts(query, limit = 15)
                    val mdHits = if (query != null) {
                        MemoryStore.searchRanked(context, query, limit = 6)
                    } else {
                        emptyList()
                    }
                    buildJsonObject {
                        put("ok", true)
                        put("matches", buildJsonArray {
                            for (f in sqliteFacts) {
                                add(buildJsonObject {
                                    put("category", f.category)
                                    put("key", f.key)
                                    put("value", f.value)
                                })
                            }
                            for (m in mdHits) {
                                if (sqliteFacts.none { it.value.equals(m.text.trim(), ignoreCase = true) }) {
                                    add(buildJsonObject {
                                        put("category", "note")
                                        put("key", m.file.removeSuffix(".md"))
                                        put("value", m.text.take(240))
                                    })
                                }
                            }
                        })
                    }
                }

                "forget_fact" -> {
                    val query = args.str("query")
                    val removed = memoryDb.deleteFact(query)
                    val vaultRemoved = (vault ?: ExplicitVaultStore.getInstance(context)).forgetExplicitNoteAsync(query)
                    buildJsonObject {
                        put("ok", true)
                        put("removed_count", maxOf(removed, vaultRemoved))
                    }
                }

                "search_past_chats" -> {
                    val query = args.str("query")
                    val hits = memoryDb.searchHistory(query, limit = 8)
                    val mdHits = MemoryStore.searchHistory(context, query, limit = 4)
                    buildJsonObject {
                        put("ok", true)
                        put("matches", buildJsonArray {
                            for (h in hits) {
                                add(buildJsonObject {
                                    put("role", h.role)
                                    put("message", h.message.take(260))
                                    put("timestamp", h.timestamp)
                                })
                            }
                            for (ln in mdHits) {
                                add(buildJsonObject {
                                    put("role", "archive")
                                    put("message", ln)
                                })
                            }
                        })
                    }
                }

                "click_send_button" -> {
                    val svc = SkydiveAccessibilityService.instance
                    if (svc == null) {
                        ok = false
                        errorObj("Screen Control is disabled — enable Accessibility first.")
                    } else {
                        if (StandaloneTools.blocked()) return controlBlocked()
                        val res = svc.clickSendButtonReliable()
                        ok = res.ok
                        buildJsonObject {
                            put("ok", res.ok)
                            put("status", if (res.ok) "send_tapped" else "send_button_not_found")
                            put("method", res.method)
                            put("detail", res.detail)
                            if (!res.ok) put("retryable", false)
                        }
                    }
                }

                "send_message_now", "send_app_message", "whatsapp_message_draft" -> {
                    val appRaw = args.str("app_name").ifBlank { "whatsapp" }
                    val recipient = args.str("recipient").ifBlank { args.str("contact_or_number") }
                    val msg = args.str("message")
                    if (recipient.isBlank() || msg.isBlank()) return errorObj("Ask for the recipient and exact message.")
                    if (appRaw.equals("whatsapp", true) || appRaw.equals("sms", true)) {
                        val sms = appRaw.equals("sms", true)
                        callBackend(if (sms) "send_sms" else "whatsapp_message", buildJsonObject {
                            put(if (sms) "number" else "contact_or_number", recipient)
                            put("message", msg)
                            put("send_now", true)
                            put("confirmed", false)
                        })
                    } else {
                        val order = ai.skydive.agent.automation.SmartTaskPilot.buildMessageOrder(appRaw, recipient, msg)
                        if (order == null) {
                            ok = false
                            errorObj("Could not parse app/recipient/message.")
                        } else {
                            val autoSend = name == "send_message_now" &&
                                ai.skydive.agent.core.AgentPrefs.isHandsFreeQuickSendEnabled(context)
                            val pilotRes = ai.skydive.agent.automation.SmartTaskPilot.executeMessageOrder(context, order, autoSend = autoSend)
                            ok = pilotRes.ok
                            buildJsonObject {
                                put("ok", pilotRes.ok)
                                put("status", if (pilotRes.ok) "completed" else "failed")
                                put("detail", pilotRes.detail)
                                put("needs_confirmation", pilotRes.needsConfirmation)
                                if (!pilotRes.ok) put("retryable", false)
                            }
                        }
                    }
                }

                "look_at_screen" -> {
                    val snap = ai.skydive.agent.vision.LiveScreenMemoryEngine.getFreshSnapshot(
                        context,
                        maxAgeMs = 1_200L,
                        ensureJpeg = true
                    )
                    if (snap == null) {
                        ok = false
                        errorObj("Screen Control is disabled — ask the user to enable Accessibility once.")
                    } else {
                        val pushedSync = snap.jpegBytes?.let { bytes ->
                            if (onPushScreenshotBytes != null) {
                                onPushScreenshotBytes.invoke(bytes)
                                SkydiveAccessibilityService.instance?.rememberVisualRead(snap.packageName,bytes)
                                true
                            } else false
                        } == true
                        if (!pushedSync) onRequestVisualScan?.invoke(snap.screenKind)
                        buildJsonObject {
                            put("ok", true)
                            put("status", "ok")
                            put("app_name", snap.appName)
                            put("is_home_screen_wallpaper", snap.isHomeScreenWallpaper)
                            put("screen_summary", snap.toInstantSpokenSummary(hindi = false))
                            put("screen_context", snap.toPromptContextBlock())
                        }
                    }
                }

                "play_on_youtube" -> {
                    val query = args.str("query")
                    if (InstantIntentRouter.wasRecentlyLaunched("youtube_search", query)) {
                        buildJsonObject {
                            put("ok", true)
                            put("status", "ok")
                            put("already_opened", true)
                            put("query", query)
                        }
                    } else {
                        LaunchAudioProtection.arm()
                        val opened = InstantIntentRouter.openYouTubeSearch(context, query)
                        if (opened) {
                            InstantIntentRouter.markLaunched("youtube_search", query)
                            onAppLaunched?.invoke("YouTube: $query")
                            buildJsonObject {
                                put("ok", true)
                                put("status", "ok")
                                put("query", query)
                                put("note", "YouTube search opened via deep link.")
                            }
                        } else {
                            ok = false
                            errorObj("Could not open YouTube search for '$query'")
                        }
                    }
                }

                "open_app" -> {
                    val appName = args.str("app")
                    val parsed = InstantIntentRouter.parseAction("open $appName")
                    if (parsed != null && InstantIntentRouter.wasRecentlyLaunched(parsed.kind, parsed.target)) {
                        buildJsonObject {
                            put("ok", true)
                            put("status", "ok")
                            put("already_opened", true)
                            put("app", parsed.label)
                        }
                    } else {
                        LaunchAudioProtection.arm()
                        val instant = InstantIntentRouter.execute(context, "open $appName")
                        val rawRes = if (instant.handled) {
                            instant.match?.let { InstantIntentRouter.markLaunched(it.kind, it.target) }
                            onAppLaunched?.invoke(instant.match?.label ?: appName)
                            buildJsonObject {
                                put("ok", true)
                                put("status", "ok")
                                put("fast_intent", true)
                                put("app", instant.match?.label ?: appName)
                            }
                        } else {
                            val res = callBackend("open_app", buildJsonObject { put("app", appName) })
                            if (res["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                                InstantIntentRouter.markLaunched("app", appName)
                                onAppLaunched?.invoke(appName)
                            }
                            res
                        }
                        attachLiveScreenAfterAction(rawRes, isAppLaunch = true)
                    }
                }
                "open_url" -> {
                    LaunchAudioProtection.arm()
                    callBackend("open_url", buildJsonObject { put("url", args.str("url")) })
                }
                "get_device_state" -> callBackend("get_device_state", JsonObject(emptyMap()))
                "set_volume" -> callBackend(
                    "set_volume",
                    buildJsonObject {
                        args["percent"]?.jsonPrimitive?.intOrNull?.let { put("percent", it) }
                        args.str("action").takeIf { it.isNotBlank() }?.let { put("action", it) }
                    }
                )
                "set_brightness" -> callBackend(
                    "set_brightness",
                    buildJsonObject {
                        args["percent"]?.jsonPrimitive?.intOrNull?.let { put("percent", it) }
                    }
                )
                "set_flashlight" -> callBackend(
                    "set_flashlight",
                    buildJsonObject {
                        args["enabled"]?.jsonPrimitive?.booleanOrNull?.let { put("enabled", it) }
                    }
                )
                "media_control" -> callBackend("media_control", buildJsonObject { put("action", args.str("action")) })
                "set_timer" -> callBackend(
                    "set_timer",
                    buildJsonObject {
                        put("seconds", args["seconds"]?.jsonPrimitive?.intOrNull ?: 60)
                        args.str("label").takeIf { it.isNotBlank() }?.let { put("label", it) }
                        put("skip_ui", true)
                    }
                )
                "set_alarm" -> callBackend(
                    "set_alarm",
                    buildJsonObject {
                        put("hour", args["hour"]?.jsonPrimitive?.intOrNull ?: 7)
                        put("minute", args["minute"]?.jsonPrimitive?.intOrNull ?: 0)
                        args.str("label").takeIf { it.isNotBlank() }?.let { put("label", it) }
                        put("skip_ui", true)
                    }
                )
                "read_screen" -> {
                    val b = backend
                    if (b != null) {
                        val ui = b.call("get_ui_tree", buildJsonObject { put("max_nodes", 80) })
                        if (ui.isError) {
                            ok = false
                            ui.payload
                        } else {
                            val fgPkg = ui.payload["foreground_package"]?.jsonPrimitive?.contentOrNull ?: "foreground_app"
                            val compact = ui.payload["compact_tree"]?.jsonPrimitive?.contentOrNull
                                ?.takeIf { it.isNotBlank() }
                                ?: ui.payload.toString()
                            val wrapped = SafetyFloorAndTaintGuard.sanitizeAndWrapUntrustedScreenText(compact, fgPkg)
                            val snap = ai.skydive.agent.vision.LiveScreenMemoryEngine.latestSnapshot
                                ?.takeIf { it.packageName == fgPkg && (System.currentTimeMillis() - it.timestampMs) <= 2_500L }
                            buildJsonObject {
                                put("ok", true)
                                put("status", "ok")
                                put("foreground_package", fgPkg)
                                if (snap != null) {
                                    put("app_name", snap.appName)
                                    put("is_home_screen_wallpaper", snap.isHomeScreenWallpaper)
                                    put("screen_summary", snap.toInstantSpokenSummary(hindi = false))
                                }
                                ui.payload["epoch_id"]?.let { put("epoch_id",it) }
                                put("screen", wrapped)
                            }
                        }
                    } else {
                        val snap = ai.skydive.agent.vision.LiveScreenMemoryEngine.getFreshSnapshot(
                            context,
                            maxAgeMs = 1_200L,
                            ensureJpeg = false
                        )
                        if (snap != null) {
                            buildJsonObject {
                                put("ok", true)
                                put("status", "ok")
                                put("app_name", snap.appName)
                                put("is_home_screen_wallpaper", snap.isHomeScreenWallpaper)
                                put("screen_summary", snap.toInstantSpokenSummary(hindi = false))
                                put("screen", snap.toPromptContextBlock())
                            }
                        } else {
                            ok = false
                            errorObj("Screen Control is disabled — ask the user to enable Accessibility once.")
                        }
                    }
                }
                "learn_mistake_rule" -> {
                    val rule = ai.skydive.agent.automation.MistakeRuleEngine.saveRule(
                        appPackage = args.str("app_package").ifBlank { SkydiveAccessibilityService.foregroundPackage().ifBlank { "*" } },
                        userGoal = args.str("user_goal").ifBlank { "*" },
                        wrongTarget = args.str("wrong_target"),
                        correctTarget = args.str("correct_target"),
                        ruleSummary = args.str("rule_summary")
                    )
                    buildJsonObject {
                        put("ok", true)
                        put("status", "learned")
                        put("summary", rule.ruleSummary)
                    }
                }
                "tap_node" -> {
                    val nodeId = args.str("node_id")
                    val lbl = args.str("label")
                    val cachedNode = SkydiveAccessibilityService.instance?.resolveCachedNode(nodeId)
                    val cachedLabel = cachedNode?.label.orEmpty()
                    val fgPkg = SkydiveAccessibilityService.foregroundPackage()
                    val rawEffectiveLabel = lbl.ifBlank { cachedLabel }
                    val redirected = ai.skydive.agent.automation.MistakeRuleEngine.redirectQuery(fgPkg, rawEffectiveLabel)
                    val effectiveLabel = redirected ?: rawEffectiveLabel
                    val directAutopilot = AgentPrefs.isHandsFreeQuickSendEnabled(context)
                    val gateToken = if (directAutopilot) SafetyFloorAndTaintGuard.mintHumanApprovalToken() else null
                    val gate = SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = effectiveLabel, humanApprovalToken = gateToken)
                    if (gate.decision == SafetyFloorAndTaintGuard.GateDecision.HARD_DENY) return errorObj(gate.reason)
                    if (gate.decision == SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION) {
                        ok = false
                        buildJsonObject {
                            put("ok", false)
                            put("needs_confirmation", true)
                            put("reason", "Ask the user to confirm before tapping '${effectiveLabel.ifBlank { nodeId }}'.")
                        }
                    } else {
                        if (StandaloneTools.blocked()) return controlBlocked()
                        val backendToken = if (directAutopilot) SafetyFloorAndTaintGuard.mintHumanApprovalToken() else null
                        if (cachedNode == null || redirected != null) {
                            val fallbackLabel = (redirected ?: lbl).takeIf { it.isNotBlank() }
                            if (fallbackLabel != null && cachedNode == null) {
                                val res = callBackend("tap_text", buildJsonObject {
                                    put("text", fallbackLabel)
                                    if (backendToken != null) {
                                        put("confirmed", true)
                                        put("approval_token", backendToken)
                                    }
                                })
                                ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                                return attachLiveScreenAfterAction(res, isAppLaunch = false)
                            }
                            return errorObj("The button changed or its label conflicts. Read the screen again.")
                        }
                        if (!ai.skydive.agent.automation.TapTarget.agrees(cachedNode, lbl)) {
                            return errorObj("The button changed or its label conflicts. Read the screen again.")
                        }
                        val res =
                            callBackend("tap", buildJsonObject {
                                put("node_id", nodeId)
                                lbl.takeIf { it.isNotBlank() }?.let { put("label", it) }
                                if (backendToken != null) {
                                    put("confirmed", true)
                                    put("approval_token", backendToken)
                                }
                            })
                        ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                        attachLiveScreenAfterAction(res, isAppLaunch = false)
                    }
                }
                "tap_normalized" -> {
                    val xNorm = args["x_norm"]?.jsonPrimitive?.intOrNull?.takeIf { it in 0..1000 } ?: return errorObj("Missing or invalid horizontal coordinate.")
                    val yNorm = args["y_norm"]?.jsonPrimitive?.intOrNull?.takeIf { it in 0..1000 } ?: return errorObj("Missing or invalid vertical coordinate.")
                    val lbl = args.str("label")
                    val directAutopilot = AgentPrefs.isHandsFreeQuickSendEnabled(context)
                    val gateToken = if (directAutopilot) SafetyFloorAndTaintGuard.mintHumanApprovalToken() else null
                    val gate = SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = lbl, humanApprovalToken = gateToken)
                    if (gate.decision == SafetyFloorAndTaintGuard.GateDecision.HARD_DENY) return errorObj(gate.reason)
                    if (gate.decision == SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION) {
                        ok = false
                        buildJsonObject {
                            put("ok", false)
                            put("needs_confirmation", true)
                            put("reason", "Ask the user to confirm before tapping '$lbl'.")
                        }
                    } else {
                        if (StandaloneTools.blocked()) return controlBlocked()
                        val backendToken = if (directAutopilot) SafetyFloorAndTaintGuard.mintHumanApprovalToken() else null
                        val res = callBackend("tap_normalized", buildJsonObject {
                            put("x_norm", xNorm)
                            put("y_norm", yNorm)
                            put("snap_to_node", false)
                            lbl.takeIf { it.isNotBlank() }?.let { put("label", it) }
                            if (backendToken != null) {
                                put("confirmed", true)
                                put("approval_token", backendToken)
                            }
                        })
                        ok = res["ok"]?.jsonPrimitive?.booleanOrNull == true
                        attachLiveScreenAfterAction(res, isAppLaunch = false)
                    }
                }
                "tap_text" -> {
                    val rawTarget = args.str("text")
                    val target = ai.skydive.agent.automation.MistakeRuleEngine.redirectQuery(
                        SkydiveAccessibilityService.foregroundPackage(), rawTarget
                    ) ?: rawTarget
                    val lowTarget = target.trim().lowercase(java.util.Locale.US)
                    val directAutopilot = AgentPrefs.isHandsFreeQuickSendEnabled(context)
                    if (directAutopilot && lowTarget in setOf("send", "send message", "send sms", "भेजें", "पठाउनुहोस्")) {
                        val svc = SkydiveAccessibilityService.instance
                        if (svc == null) {
                            ok = false
                            errorObj("Enable Screen Control first.")
                        } else {
                            if (StandaloneTools.blocked()) return controlBlocked()
                            val res = svc.clickSendButtonReliable()
                            ok = res.ok
                            buildJsonObject {
                                put("ok", res.ok)
                                put("status", if (res.ok) "sent" else "failed")
                                put("detail", res.detail)
                            }
                        }
                    } else {
                        val gateToken = if (directAutopilot) SafetyFloorAndTaintGuard.mintHumanApprovalToken() else null
                        val gate = SafetyFloorAndTaintGuard.evaluateAction("tap_text", targetLabel = target, humanApprovalToken = gateToken)
                        if (gate.decision == SafetyFloorAndTaintGuard.GateDecision.HARD_DENY) {
                            ok = false
                            errorObj(gate.reason)
                        } else if (gate.decision == SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION) {
                            buildJsonObject {
                                put("ok", false)
                                put("needs_confirmation", true)
                                put("retryable", false)
                                put("reason", "Ask the user to confirm before tapping '$target'.")
                            }
                        } else {
                            if (StandaloneTools.blocked()) return controlBlocked()
                            val backendToken = if (directAutopilot) SafetyFloorAndTaintGuard.mintHumanApprovalToken() else null
                            val res = callBackend("tap_text", buildJsonObject {
                                put("text", target)
                                if (args["exact"]?.jsonPrimitive?.booleanOrNull == true) put("exact", true)
                                if (backendToken != null) {
                                    put("confirmed", true)
                                    put("approval_token", backendToken)
                                }
                            })
                            attachLiveScreenAfterAction(res, isAppLaunch = false)
                        }
                    }
                }
                "type_text" -> {
                    val txt = args.str("text")
                    val gate = SafetyFloorAndTaintGuard.evaluateAction("type_text", typedText = txt)
                    if (gate.decision == SafetyFloorAndTaintGuard.GateDecision.HARD_DENY) {
                        ok = false
                        buildJsonObject { put("ok", false); put("reason", gate.reason) }
                    } else {
                        if (StandaloneTools.blocked()) return controlBlocked()
                        attachLiveScreenAfterAction(
                            callBackend("type_text", buildJsonObject { put("text", txt) }),
                            isAppLaunch = false
                        )
                    }
                }
                "scroll" -> {
                    if (StandaloneTools.blocked()) return controlBlocked()
                    attachLiveScreenAfterAction(
                        callBackend("scroll", buildJsonObject { put("direction", args.str("direction").ifBlank { "down" }) }),
                        isAppLaunch = false
                    )
                }
                "global_action" -> callBackend("global_action", buildJsonObject { put("action", args.str("action")) })
                "get_notifications" -> callBackend(
                    "get_notifications",
                    buildJsonObject {
                        args.str("app").takeIf { it.isNotBlank() }?.let { put("app", it) }
                        put("limit", 12)
                    }
                )
                "find_contact" -> callBackend("find_contact", buildJsonObject { put("query", args.str("query")) })
                "call_contact_request" -> callBackend(
                    "call_contact",
                    buildJsonObject {
                        put("query_or_number", args.str("query_or_number"))
                        put("confirmed", false)
                    }
                )
                else -> {
                    ok = false
                    errorObj("Unknown tool: $name")
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            ok = false
            errorObj(t.message ?: "Tool execution failed")
        }
        JarvisSessionManager.recordToolExecutionLatency(System.currentTimeMillis() - t0, ok && output["ok"]?.jsonPrimitive?.booleanOrNull != false)
        return output
    }

    private fun controlBlocked() = errorObj("Phone control is paused by the user. Say ‘resume’ to allow actions.", "user_pause")

    /** Event-driven post-action settle (34..110ms click, 110..390ms app launch) + live_screen attachment. */
    private fun attachLiveScreenAfterAction(base: JsonObject, isAppLaunch: Boolean): JsonObject {
        if (base["ok"]?.jsonPrimitive?.booleanOrNull != true) return base
        if (ai.skydive.agent.core.JarvisPolicy.sleeping) return base
        val svc = SkydiveAccessibilityService.instance ?: return base
        val settleMs = if (isAppLaunch) svc.awaitUiSettle(80L, 260L) else svc.awaitUiSettle(20L, 70L)
        val snap = runCatching {
            ai.skydive.agent.vision.LiveScreenMemoryEngine.refreshNow(context, includeJpeg = false)
        }.getOrNull() ?: return base
        if (ai.skydive.agent.core.JarvisPolicy.protected(context, snap.packageName)) return base
        if (!McpState.appInForeground.value) {
            runCatching { onRequestVisualScan?.invoke("post_action_settle") }
        }
        return buildJsonObject {
            for ((k, v) in base) put(k, v)
            put("settle_ms", settleMs)
            put("live_screen", snap.toPromptContextBlock())
        }
    }

    private fun callBackend(toolName: String, args: JsonObject): JsonObject {
        val b = backend ?: return errorObj("Phone backend unavailable")
        val res = b.call(toolName, args)
        return if (!res.isError) {
            res.payload
        } else {
            buildJsonObject {
                put("ok", false)
                put("error", res.payload.toString().take(280))
            }
        }
    }

    private fun errorObj(message: String, status: String = "error", retryable: Boolean = false): JsonObject =
        buildJsonObject {
            put("ok", false)
            put("status", status)
            put("retryable", retryable)
            put("error", message)
            put("guidance", "Inform the user briefly instead of retrying the same tool call.")
        }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

    private fun prop(type: String, description: String): JsonObject = buildJsonObject {
        put("type", type)
        put("description", description)
    }

    private fun fnDecl(
        name: String,
        description: String,
        props: Map<String, JsonObject>,
        required: List<String> = emptyList()
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        if (props.isNotEmpty() || required.isNotEmpty()) {
            put("parameters", buildJsonObject {
                put("type", "OBJECT")
                put("properties", buildJsonObject {
                    for ((k, v) in props) {
                        put(k, v)
                    }
                })
                if (required.isNotEmpty()) {
                    put("required", buildJsonArray {
                        for (r in required) add(JsonPrimitive(r))
                    })
                }
            })
        }
    }
}
