package ai.skydive.agent.agent

import ai.skydive.agent.automation.TapTarget

import ai.skydive.agent.core.JarvisPolicy
import kotlinx.coroutines.asContextElement
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.capabilities.ContactsAndCommsHub
import ai.skydive.agent.capabilities.FileOpsHub
import ai.skydive.agent.capabilities.ImageToolsHub
import ai.skydive.agent.capabilities.MacroHub
import ai.skydive.agent.capabilities.MacroStep
import ai.skydive.agent.capabilities.SystemSettingsHub
import ai.skydive.agent.capabilities.WindowControlHub
import ai.skydive.agent.core.ActivityJournal
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.AutomationFeature
import ai.skydive.agent.core.AutomationSettings
import ai.skydive.agent.core.PendingConfirmation
import ai.skydive.agent.mcp.McpBackend
import ai.skydive.agent.mcp.McpPromptArgument
import ai.skydive.agent.mcp.McpPromptDefinition
import ai.skydive.agent.mcp.McpPromptMessage
import ai.skydive.agent.mcp.McpResourceDefinition
import ai.skydive.agent.mcp.McpToolCallResult
import ai.skydive.agent.mcp.McpToolDefinition
import ai.skydive.agent.mcp.ToolError
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.OverlayHighlight
import ai.skydive.agent.service.OverlayBadge
import ai.skydive.agent.capabilities.CrossScriptMatcher
import ai.skydive.agent.service.SkydiveNotificationService
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Production-grade, zero-crash Full-Device PhoneAgentBackend v2.0 implementing McpBackend.
 */
class PhoneAgentBackend(internal val context: Context) : McpBackend {

    companion object {
        // Word-boundary matched so non-destructive UI labels like "Information", "Latest Posts",
        // "Remove background", or "Upload" tab never falsely pause the assistant.
        private val RISKY_KEYWORDS = listOf(
            "delete", "erase", "uninstall", "format sdcard", "factory reset", "clear data",
            "publish", "go live", "pay now", "purchase", "buy now", "checkout",
            "transfer money", "send money", "send_message", "send message",
            "submit order", "place order"
        )
        private val RISKY_REGEXES = RISKY_KEYWORDS.map { kw ->
            kw to Regex("(?<![a-z0-9])${Regex.escape(kw)}(?![a-z0-9])", RegexOption.IGNORE_CASE)
        }
        // All backends expose the same context-free schemas. Store only the immutable
        // definitions, never a backend instance or an Activity.
        private val catalogLock = Any()
        @Volatile private var sharedCatalog: List<McpToolDefinition>? = null
        private const val MAX_BATCH_STEPS = 20
        private const val MAX_WAIT_MS = 5_000L
        private const val WAIT_SLICE_MS = 50L
        private val inMcpToolScope = ThreadLocal.withInitial { false }
        private val GATED_MCP_MUTATION_TOOLS = setOf(
            "tap", "tap_text", "tap_normalized", "select_screen_item", "long_press", "double_tap", "pinch_zoom",
            "swipe", "drag_step", "scroll_and_open_item", "scroll", "auto_scroll", "reels_autoscroll", "social_inbox_sweep",
            "reply_notification", "messenger_message", "type_text", "paste_text", "global_action",
            "window_control", "open_app", "run_batch", "run_macro"
        )
    }

    override fun listTools(): List<McpToolDefinition> {
        sharedCatalog?.let { return it }
        return synchronized(catalogLock) {
            sharedCatalog ?: java.util.Collections.unmodifiableList(buildToolDefinitions())
                .also { sharedCatalog = it }
        }
    }

    private fun buildToolDefinitions(): List<McpToolDefinition> = listOf(
        // --- Status & Mode ---
        tool(
            "get_status",
            "Returns Skydive mode, epoch_id, foreground package, screen size, readiness flags, ad-skip count, and pending message count.",
            emptySchema()
        ),
        tool(
            "set_mode",
            "Switch Skydive mode between 'guide' (highlight only), 'act' (perform actions), and 'pause' (manual user control).",
            schema(
                required = listOf("mode"),
                "mode" to propEnum("string", listOf("guide", "act", "pause"), "Target operating mode")
            )
        ),
        tool(
            "get_device_state",
            "Returns battery %, charging status, Wi-Fi/network state, media volume %, brightness %, DND status, flashlight state, foreground app, and free storage bytes.",
            emptySchema()
        ),

        // --- Screen Inspection & Multi-Touch Automation ---
        tool(
            "get_ui_tree",
            "Captures a compact, interactive opaque #P UI tree snapshot of the current phone screen with bounds, labels, and epoch_id.",
            schema(
                required = emptyList(),
                "max_nodes" to prop("integer", "Maximum visible nodes to return (1..120, default 90)")
            )
        ),
        tool(
            "tap",
            "Tap a UI element by node_id (opaque #P, preferring fast ACTION_CLICK) or pixel coordinates (x, y). Guarded by epoch_id. Risky actions require confirmed=true.",
            schema(
                required = emptyList(),
                "node_id" to prop("string", "Node ID from get_ui_tree, e.g. '#P4'"),
                "x" to prop("number", "Pixel X coordinate fallback (clamped to screen)"),
                "y" to prop("number", "Pixel Y coordinate fallback (clamped to screen)"),
                "epoch_id" to prop("integer", "Expected epoch_id from get_ui_tree to prevent stale clicks"),
                "label" to prop("string", "Short human caption shown on overlay highlight"),
                "action_risk" to prop("string", "Optional risk tag ('delete', 'publish', 'pay', 'send_message')"),
                "require_confirmation" to prop("boolean", "Safety gate flag"),
                "confirmed" to prop("boolean", "Must be true after user confirmation for risky actions"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "tap_text",
            "Find and tap a visible button directly by its visible label or content description in ONE call (skips an extra get_ui_tree).",
            schema(
                required = listOf("text"),
                "text" to prop("string", "Visible button text or label to find and tap"),
                "exact" to prop("boolean", "Require exact case-insensitive match (default false)"),
                "epoch_id" to prop("integer", "Expected epoch_id"),
                "action_risk" to prop("string", "Optional risk tag"),
                "confirmed" to prop("boolean", "Must be true for risky button taps"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "long_press",
            "Long-press a UI element by node_id, visible text, or (x, y) pixel coordinates (opens context menus, message reactions, or selection).",
            schema(
                required = emptyList(),
                "node_id" to prop("string", "Optional node_id from get_ui_tree"),
                "text" to prop("string", "Optional visible label to find and long-press"),
                "x" to prop("number", "Optional pixel X fallback"),
                "y" to prop("number", "Optional pixel Y fallback"),
                "duration_ms" to prop("integer", "Hold duration in ms (450..2000, default 650)"),
                "epoch_id" to prop("integer", "Expected epoch_id"),
                "action_risk" to prop("string", "Optional risk tag"),
                "confirmed" to prop("boolean", "Required for risky actions")
            )
        ),
        tool(
            "double_tap",
            "Double-tap a UI element by node_id or (x, y) coordinates (useful for liking Reels/Shorts, zooming photos/maps, or YouTube seek).",
            schema(
                required = emptyList(),
                "node_id" to prop("string", "Optional node_id from get_ui_tree"),
                "x" to prop("number", "Optional pixel X (defaults to screen center)"),
                "y" to prop("number", "Optional pixel Y (defaults to screen center)"),
                "epoch_id" to prop("integer", "Expected epoch_id")
            )
        ),
        tool(
            "pinch_zoom",
            "Perform a simultaneous 2-finger pinch or spread gesture (scale > 1.0 zooms in, scale < 1.0 zooms out).",
            schema(
                required = listOf("scale"),
                "scale" to prop("number", "Zoom factor: e.g. 1.8 to zoom in, 0.5 to zoom out (0.3..3.0)"),
                "center_x" to prop("number", "Optional pinch center X"),
                "center_y" to prop("number", "Optional pinch center Y"),
                "duration_ms" to prop("integer", "Gesture duration in ms (180..800, default 320)"),
                "epoch_id" to prop("integer", "Expected epoch_id")
            )
        ),
        tool(
            "wait_for_screen",
            "Event-driven wait for the active screen window/content to update (zero busy polling).",
            schema(
                required = emptyList(),
                "timeout_ms" to prop("integer", "Max wait duration in ms (50..10000, default 1500)")
            )
        ),
        tool(
            "wait_for_text",
            "Event-driven wait until a visible UI element matching 'text' appears on screen.",
            schema(
                required = listOf("text"),
                "text" to prop("string", "Target text or label to wait for"),
                "exact" to prop("boolean", "Exact case-insensitive match (default false)"),
                "timeout_ms" to prop("integer", "Max wait duration in ms (100..15000, default 5000)")
            )
        ),
        tool(
            "swipe",
            "Perform a smooth curved swipe gesture between pixel coordinates (start_x, start_y) -> (end_x, end_y). Guarded by epoch_id.",
            schema(
                required = listOf("start_x", "start_y", "end_x", "end_y"),
                "start_x" to prop("number", "Start pixel X"),
                "start_y" to prop("number", "Start pixel Y"),
                "end_x" to prop("number", "End pixel X"),
                "end_y" to prop("number", "End pixel Y"),
                "duration_ms" to prop("integer", "Swipe duration in ms (180..600, default 260)"),
                "epoch_id" to prop("integer", "Expected epoch_id")
            )
        ),
        tool(
            "scroll",
            "Scroll the active screen smoothly in a direction ('up', 'down', 'left', 'right'). Guarded by epoch_id.",
            schema(
                required = listOf("direction"),
                "direction" to propEnum("string", listOf("up", "down", "left", "right"), "Scroll direction"),
                "epoch_id" to prop("integer", "Expected epoch_id")
            )
        ),
        tool(
            "type_text",
            "Instantly injects full text into a node_id or focused/first editable field using ACTION_SET_TEXT with automatic clipboard-paste fallback.",
            schema(
                required = listOf("text"),
                "text" to prop("string", "Complete text string to inject immediately"),
                "node_id" to prop("string", "Optional target input node_id from get_ui_tree"),
                "submit" to prop("boolean", "Send IME enter/submit after injecting text (default false)"),
                "epoch_id" to prop("integer", "Expected epoch_id"),
                "action_risk" to prop("string", "Optional risk tag"),
                "confirmed" to prop("boolean", "Explicit user confirmation for risky submissions"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "paste_text",
            "Paste the current Android clipboard into a node_id or focused editable field using ACTION_PASTE.",
            schema(
                required = emptyList(),
                "node_id" to prop("string", "Optional target input node_id"),
                "epoch_id" to prop("integer", "Expected epoch_id")
            )
        ),
        tool(
            "global_action",
            "Execute an Android system navigation action: home, back, recents, notifications, quick_settings, lock_screen, take_screenshot, power_dialog, split_screen, or all_apps.",
            schema(
                required = listOf("action"),
                "action" to propEnum(
                    "string",
                    listOf("home", "back", "recents", "notifications", "quick_settings", "lock_screen", "take_screenshot", "power_dialog", "split_screen", "all_apps"),
                    "System action"
                ),
                "epoch_id" to prop("integer", "Expected epoch_id")
            )
        ),
        tool(
            "drag_step",
            "Joyride-style continuous held-pointer drag across commands using Android continueStroke (down -> move -> up -> cancel, 10s safety expiry).",
            schema(
                required = listOf("phase", "gesture_id"),
                "phase" to propEnum("string", listOf("down", "move", "up", "cancel"), "Pointer phase"),
                "gesture_id" to prop("integer", "Strictly increasing unique drag ID"),
                "x" to prop("integer", "Screen X coordinate in pixels"),
                "y" to prop("integer", "Screen Y coordinate in pixels")
            )
        ),
        tool(
            "window_control",
            "Arora-style Android window control: minimize_window, close_window, snap_left/snap_right/split_screen, maximize_window/restore_window, switch_window, or list_windows.",
            schema(
                required = listOf("action"),
                "action" to propEnum(
                    "string",
                    listOf("minimize_window", "close_window", "snap_left", "snap_right", "split_screen", "maximize_window", "restore_window", "switch_window", "list_windows"),
                    "Window management operation"
                ),
                "app" to prop("string", "Optional app label when closing a specific open window")
            )
        ),
        tool(
            "youtube_search",
            "Open YouTube search results directly for a query. With auto_play=true, taps the first matching video automatically.",
            schema(
                required = listOf("query"),
                "query" to prop("string", "Video, creator, channel, or song query"),
                "auto_play" to prop("boolean", "Tap the first matching video result automatically (default true)")
            )
        ),
        tool(
            "open_url",
            "Open any web URL or deep link directly in the default browser or matching app.",
            schema(
                required = listOf("url"),
                "url" to prop("string", "HTTPS URL or deep link to open")
            )
        ),
        tool(
            "skip_ad",
            "Immediately detect and tap a visible 'Skip', 'Skip Ad', 'Skip Ads', or promo dismiss button on the active screen.",
            emptySchema()
        ),
        tool(
            "set_auto_skip_ads",
            "Enable or disable the live background YouTube/media ad & promo auto-skipper (default ON, 0% idle CPU).",
            schema(
                required = listOf("enabled"),
                "enabled" to prop("boolean", "True to automatically skip skippable ads in media apps")
            )
        ),
        tool(
            "capture_screen",
            "Capture a live compressed JPEG screenshot of the Android screen (Android 11+) plus visible UI summary.",
            schema(
                required = emptyList(),
                "include_base64" to prop("boolean", "Include JPEG base64 payload (default false)")
            )
        ),
        tool(
            "extract_screen_text",
            "Capture the live screen and run $0 offline ML Kit OCR (Latin + Devanagari/Hindi) to read text from images, videos, canvas apps, or non-selectable screens.",
            schema(
                required = emptyList(),
                "script" to propEnum("string", listOf("auto", "latin", "devanagari"), "OCR script selection (default 'auto')"),
                "copy_to_clipboard" to prop("boolean", "Copy extracted text directly to Android clipboard (default false)")
            )
        ),
        tool(
            "ocr_image",
            "Run $0 offline ML Kit OCR (Latin + Devanagari/Hindi) on an image file path or MediaStore content:// URI.",
            schema(
                required = listOf("input_path_or_uri"),
                "input_path_or_uri" to prop("string", "Image path in permitted storage or content:// URI"),
                "script" to propEnum("string", listOf("auto", "latin", "devanagari"), "OCR script selection (default 'auto')"),
                "copy_to_clipboard" to prop("boolean", "Copy extracted text to clipboard (default false)")
            )
        ),
        tool(
            "list_windows",
            "List currently open interactive Android windows (active app, split-screen halves, bounds, and titles).",
            emptySchema()
        ),
        tool(
            "open_app",
            "Launch an installed Android app immediately by package name or fuzzy app label.",
            schema(
                required = listOf("app"),
                "app" to prop("string", "App label or exact package name")
            )
        ),
        tool(
            "list_installed_apps",
            "List launchable Android apps installed on this phone with display label and package name.",
            schema(
                required = emptyList(),
                "query" to prop("string", "Optional case-insensitive filter substring"),
                "limit" to prop("integer", "Max apps to return (1..200, default 60)")
            )
        ),
        tool(
            "run_batch",
            "Execute up to 20 ordered steps in ONE HTTP round-trip with per-step duration_ms.",
            schema(
                required = listOf("steps"),
                "steps" to buildJsonObject {
                    put("type", "array")
                    put("description", "Ordered list of up to 20 step objects: { \"tool\": \"...\", \"args\": { ... } }")
                    put("items", buildJsonObject { put("type", "object") })
                },
                "epoch_id" to prop("integer", "Expected starting epoch_id"),
                "stop_on_error" to prop("boolean", "Abort remaining steps if any step fails (default true)"),
                "confirmed" to prop("boolean", "Explicit confirmation if any step triggers a sensitive action"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),

        // --- Contacts, Calls, WhatsApp, SMS & Notifications ---
        tool(
            "find_contact",
            "Search Android contacts and saved family/nickname aliases (e.g. 'father', 'papa', 'Rahul'). Never hallucinates numbers.",
            schema(
                required = listOf("query"),
                "query" to prop("string", "Contact name, nickname/relationship, or phone number"),
                "limit" to prop("integer", "Max matches (1..20, default 6)")
            )
        ),
        tool(
            "save_alias",
            "Save a personal relationship or nickname alias (e.g., alias='father', contact_name='Rajesh', phone_number='+1... / +44... / +977... / +91...').",
            schema(
                required = listOf("alias"),
                "alias" to prop("string", "Relationship or nickname (e.g. 'father', 'mom', 'brother')"),
                "contact_name" to prop("string", "Display name to remember"),
                "phone_number" to prop("string", "Phone number to remember")
            )
        ),
        tool(
            "call_contact",
            "Call a contact or number. When confirmed=false (default), opens the dialer preview and prompts the user to confirm. Places live call ONLY when confirmed=true.",
            schema(
                required = listOf("query_or_number"),
                "query_or_number" to prop("string", "Contact name, saved alias ('father'), or phone number"),
                "confirmed" to prop("boolean", "Must be true to place live call via ACTION_CALL"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "whatsapp_message",
            "Open a WhatsApp chat pre-filled with a message via deep link. Taps Send ONLY when send_now=true AND confirmed=true.",
            schema(
                required = listOf("contact_or_number", "message"),
                "contact_or_number" to prop("string", "Contact name, alias, or phone number"),
                "message" to prop("string", "Message text to pre-fill"),
                "send_now" to prop("boolean", "Attempt to tap WhatsApp Send button (default false)"),
                "confirmed" to prop("boolean", "Must be true when send_now=true"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "send_sms",
            "Open an SMS draft immediately, or send directly via SmsManager ONLY when confirmed=true.",
            schema(
                required = listOf("number", "message"),
                "number" to prop("string", "Recipient phone number or contact name"),
                "message" to prop("string", "SMS body text"),
                "confirmed" to prop("boolean", "Must be true to send directly"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "get_notifications",
            "Read active Android notifications (when Skydive Notification Reader is enabled in Permissions), optionally filtered by app.",
            schema(
                required = emptyList(),
                "app" to prop("string", "Optional app name or package filter"),
                "limit" to prop("integer", "Max notifications to return (1..40, default 15)"),
                "dismiss_all" to prop("boolean", "Clear all dismissible notifications (requires confirmed=true)"),
                "confirmed" to prop("boolean", "Required when dismiss_all=true")
            )
        ),

        // --- Hardware Torch, Alarms/Timers, System Settings, Panels, Clipboard & Music ---
        tool(
            "set_flashlight",
            "Turn the phone's hardware LED flashlight/torch on, off, or toggle it (omit enabled to toggle).",
            schema(
                required = emptyList(),
                "enabled" to prop("boolean", "True for on, false for off, or omit to toggle")
            )
        ),
        tool(
            "set_timer",
            "Start a native Android Clock countdown timer in seconds.",
            schema(
                required = listOf("seconds"),
                "seconds" to prop("integer", "Countdown duration in seconds (1..86400)"),
                "label" to prop("string", "Optional timer label"),
                "skip_ui" to prop("boolean", "Start silently in background without opening Clock UI (default true)")
            )
        ),
        tool(
            "set_alarm",
            "Set a native Android Clock alarm for hour (0..23) and minute (0..59).",
            schema(
                required = listOf("hour", "minute"),
                "hour" to prop("integer", "24-hour clock hour (0..23)"),
                "minute" to prop("integer", "Minute (0..59)"),
                "label" to prop("string", "Optional alarm label"),
                "skip_ui" to prop("boolean", "Set silently without opening Clock UI (default true)")
            )
        ),
        tool(
            "set_volume",
            "Adjust phone volume for media, ring, alarm, or call streams.",
            schema(
                required = emptyList(),
                "stream" to propEnum("string", listOf("media", "ring", "alarm", "call"), "Audio stream (default 'media')"),
                "action" to propEnum("string", listOf("up", "down", "mute", "unmute", "max", "level"), "Volume action"),
                "level" to prop("integer", "Optional exact volume percentage 0..100"),
                "percent" to prop("integer", "Alias for level (0..100)")
            )
        ),
        tool(
            "set_brightness",
            "Set screen brightness percentage (1..100) or toggle auto-brightness.",
            schema(
                required = emptyList(),
                "level" to prop("integer", "Brightness percent 1..100"),
                "percent" to prop("integer", "Alias for level (1..100)"),
                "auto" to prop("boolean", "Enable or disable automatic brightness")
            )
        ),
        tool(
            "set_screen_timeout",
            "Set screen sleep timeout in seconds (15..1800).",
            schema(
                required = listOf("seconds"),
                "seconds" to prop("integer", "Timeout in seconds (e.g. 30, 60, 120)")
            )
        ),
        tool(
            "set_auto_rotate",
            "Turn Android screen auto-rotate on or off.",
            schema(
                required = listOf("enabled"),
                "enabled" to prop("boolean", "True to enable auto-rotate, false to lock orientation")
            )
        ),
        tool(
            "set_dnd",
            "Turn Do Not Disturb mode on or off.",
            schema(
                required = listOf("enabled"),
                "enabled" to prop("boolean", "True to turn Do Not Disturb on, false to turn off")
            )
        ),
        tool(
            "open_system_panel",
            "Open an official Android Settings quick panel or system settings page (wifi, bluetooth, internet, volume, nfc, display, battery, airplane, storage, apps, developer, hotspot, location).",
            schema(
                required = listOf("panel"),
                "panel" to propEnum(
                    "string",
                    listOf("wifi", "bluetooth", "internet", "volume", "nfc", "display", "battery", "airplane", "storage", "apps", "developer", "hotspot", "location"),
                    "Panel or system settings target"
                )
            )
        ),
        tool(
            "play_music",
            "Play a local audio track from MediaStore or launch playback via MEDIA_PLAY_FROM_SEARCH.",
            schema(
                required = listOf("query"),
                "query" to prop("string", "Song, artist, mood, or local filename"),
                "app_package" to prop("string", "Optional target music app package name")
            )
        ),
        tool(
            "media_control",
            "Control active media playback (play, pause, play_pause, next, previous, stop) via Android media key events.",
            schema(
                required = listOf("action"),
                "action" to propEnum("string", listOf("play", "pause", "play_pause", "next", "previous", "stop"), "Playback control action")
            )
        ),
        tool(
            "get_clipboard",
            "Read the current plain-text content of the Android clipboard.",
            emptySchema()
        ),
        tool(
            "set_clipboard",
            "Copy plain text onto the Android clipboard.",
            schema(
                required = listOf("text"),
                "text" to prop("string", "Text to copy to clipboard"),
                "label" to prop("string", "Optional clipboard label")
            )
        ),

        // --- On-Device Macro & Routine Studio ---
        tool(
            "list_macros",
            "List all built-in and custom multi-step Skydive macros/routines (Focus Mode, Cinema Mode, Night Wind-Down, Clean Desk, plus user macros).",
            emptySchema()
        ),
        tool(
            "run_macro",
            "Execute a saved Skydive macro/routine by ID, name, or voice trigger phrase.",
            schema(
                required = listOf("name_or_id"),
                "name_or_id" to prop("string", "Macro name, ID, or trigger phrase (e.g. 'Cinema Mode')")
            )
        ),
        tool(
            "save_macro",
            "Create or update a reusable multi-step Skydive macro/routine stored locally on the phone.",
            schema(
                required = listOf("name", "steps"),
                "name" to prop("string", "Short macro display name"),
                "description" to prop("string", "Short summary of what the macro does"),
                "triggers" to buildJsonObject {
                    put("type", "array")
                    put("description", "Optional voice/chat trigger phrases")
                    put("items", buildJsonObject { put("type", "string") })
                },
                "steps" to buildJsonObject {
                    put("type", "array")
                    put("description", "Ordered list of safe macro steps: { \"tool\": \"...\", \"args\": { ... } }")
                    put("items", buildJsonObject { put("type", "object") })
                }
            )
        ),
        tool(
            "delete_macro",
            "Delete a custom user-saved macro by ID or name (built-in macros cannot be deleted).",
            schema(
                required = listOf("name_or_id"),
                "name_or_id" to prop("string", "Custom macro ID or name to delete")
            )
        ),

        // --- Confined File Manager, Soft-Delete Trash & Media ---
        tool(
            "list_files",
            "List files and folders inside permitted user storage (defaults to /storage/emulated/0).",
            schema(
                required = emptyList(),
                "path" to prop("string", "Relative or absolute path within user storage"),
                "limit" to prop("integer", "Max items to return (1..200, default 50)")
            )
        ),
        tool(
            "search_files",
            "Search permitted phone storage and MediaStore by filename query and optional extensions.",
            schema(
                required = listOf("query"),
                "query" to prop("string", "Case-insensitive filename substring"),
                "extension" to prop("string", "Optional single extension without dot"),
                "extensions" to buildJsonObject {
                    put("type", "array")
                    put("description", "Optional extensions without dot, e.g. ['mp4', 'mov']")
                    put("items", buildJsonObject { put("type", "string") })
                },
                "limit" to prop("integer", "Max results (1..100, default 30)")
            )
        ),
        tool(
            "get_file_info",
            "Get size, MIME type, modified timestamp, and content URI metadata for a file path or content:// URI.",
            schema(
                required = emptyList(),
                "path_or_uri" to prop("string", "File path within user storage or content:// URI"),
                "path" to prop("string", "Alias for path_or_uri")
            )
        ),
        tool(
            "read_text_file",
            "Read a UTF-8 text file from permitted user storage (capped at 65536 bytes; rejects binary files).",
            schema(
                required = listOf("path"),
                "path" to prop("string", "Path to text file within permitted user storage"),
                "max_bytes" to prop("integer", "Byte cap (256..65536, default 65536)")
            )
        ),
        tool(
            "list_media_files",
            "Query MediaStore for recent phone media ('video', 'image', 'audio', or 'download') returning content_uri, duration_ms, size_bytes, and path.",
            schema(
                required = emptyList(),
                "kind" to propEnum("string", listOf("video", "image", "audio", "download"), "Media category (default 'video')"),
                "limit" to prop("integer", "Max items (1..100, default 25)")
            )
        ),
        tool(
            "create_folder",
            "Create a new folder inside permitted user storage.",
            schema(
                required = listOf("path"),
                "path" to prop("string", "Relative or storage-confined folder path")
            )
        ),
        tool(
            "copy_file",
            "Copy a file or folder within permitted storage. Requires confirmed=true if overwriting an existing destination.",
            schema(
                required = listOf("source", "destination"),
                "source" to prop("string", "Source file or folder path"),
                "destination" to prop("string", "Destination path or folder"),
                "overwrite" to prop("boolean", "Allow overwriting existing file (default false)"),
                "confirmed" to prop("boolean", "Required when overwrite=true"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "move_file",
            "Move a file or folder within permitted storage. Requires confirmed=true if overwriting an existing destination.",
            schema(
                required = listOf("source", "destination"),
                "source" to prop("string", "Source path"),
                "destination" to prop("string", "Destination path or folder"),
                "overwrite" to prop("boolean", "Allow replacing existing destination (default false)"),
                "confirmed" to prop("boolean", "Required when overwrite=true"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "rename_file",
            "Rename a file or folder in place. Requires confirmed=true if overwriting.",
            schema(
                required = listOf("path", "new_name"),
                "path" to prop("string", "Existing file or folder path"),
                "new_name" to prop("string", "New filename without slashes"),
                "overwrite" to prop("boolean", "Allow replacing existing item (default false)"),
                "confirmed" to prop("boolean", "Required when overwrite=true"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "delete_file",
            "Delete a file safely. ALWAYS requires confirmed=true. Defaults to reversible soft-delete into .skydive_trash/ unless permanent=true.",
            schema(
                required = listOf("path"),
                "path" to prop("string", "File or folder path within permitted storage"),
                "permanent" to prop("boolean", "Permanently delete instead of moving to .skydive_trash/ (default false)"),
                "confirmed" to prop("boolean", "Mandatory confirmation flag"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),
        tool(
            "list_trash",
            "List reversible files currently stored in .skydive_trash/.",
            emptySchema()
        ),
        tool(
            "restore_trashed_file",
            "Restore a soft-deleted file from .skydive_trash/ back to its original folder.",
            schema(
                required = listOf("trash_name"),
                "trash_name" to prop("string", "Item name returned by delete_file or list_trash")
            )
        ),
        tool(
            "share_media_to_app",
            "Direct Intent.ACTION_SEND shortcut (requires Act mode): hands a MediaStore content:// URI straight to a target app. Rejects non-content:// URIs.",
            schema(
                required = listOf("content_uri"),
                "content_uri" to prop("string", "MediaStore content:// URI from list_media_files or get_file_info"),
                "mime_type" to prop("string", "Optional MIME type such as 'video/mp4' or 'image/jpeg'"),
                "target_package" to prop("string", "Optional target Android package, e.g. 'com.google.android.youtube'"),
                "title" to prop("string", "Optional share subject/title"),
                "text" to prop("string", "Optional share text/caption"),
                "confirmed" to prop("boolean", "Explicit user confirmation for external upload/sharing"),
                "user_confirmed" to prop("boolean", "Alias for confirmed")
            )
        ),

        // --- On-Device Offline Image Tools ($0 ML Kit) ---
        tool(
            "remove_background",
            "Remove the background from a photo locally on-device using $0 offline ML Kit Subject Segmentation and save a transparent PNG to Pictures/Skydive/.",
            schema(
                required = listOf("input_path_or_uri"),
                "input_path_or_uri" to prop("string", "Photo file path or MediaStore content:// URI"),
                "output_path" to prop("string", "Optional custom output path within permitted storage")
            )
        ),

        // --- Visual Overlay ---
        tool(
            "highlight_overlay",
            "Show a soft touch-passthrough visual highlight ring and label on screen over a node_id or pixel rectangle. Invalid/NaN/empty rects are safely ignored.",
            schema(
                required = emptyList(),
                "node_id" to prop("string", "Optional node_id from get_ui_tree"),
                "left" to prop("number", "Left pixel X"),
                "top" to prop("number", "Top pixel Y"),
                "right" to prop("number", "Right pixel X"),
                "bottom" to prop("number", "Bottom pixel Y"),
                "label" to prop("string", "Short friendly label shown beside highlight")
            )
        ),
        tool(
            "clear_overlay",
            "Remove any active highlight ring, 3-pass ink annotation, or numbered badges from Layer 1 of the floating overlay.",
            emptySchema()
        ),
        tool(
            "tap_normalized",
            "Tap using resolution-independent 0..1000 normalized screen coordinates with optional control snapping.",
            schema(
                required = listOf("x_norm", "y_norm"),
                "x_norm" to prop("integer", "Normalized X coordinate (0..1000)"),
                "y_norm" to prop("integer", "Normalized Y coordinate (0..1000)"),
                "label" to prop("string", "Exact accessible name of the requested control"),
                "snap_to_node" to prop("boolean", "Snap to a matching control center (default true). False preserves the exact point."),
                "confirmed" to prop("boolean", "User confirmation flag for risky targets")
            )
        ),
        tool(
            "draw_visual_ink",
            "Draw 3-pass contrast-safe visual ink ('spotlight', 'arrow', 'circle') and glide the Bezier SkyDrop companion over any target without clicking.",
            schema(
                required = emptyList(),
                "kind" to propEnum("string", listOf("spotlight", "arrow", "circle"), "Visual mark style (default 'spotlight')"),
                "x_norm" to prop("integer", "Target normalized X coordinate (0..1000)"),
                "y_norm" to prop("integer", "Target normalized Y coordinate (0..1000)"),
                "target_text" to prop("string", "Optional visible button/label text (EN or Hindi) to locate and highlight"),
                "label" to prop("string", "Short callout caption displayed beside the visual ink")
            )
        ),
        tool(
            "show_numbered_badges",
            "Overlay numbered circular badges (1..48) onto all visible interactive controls on the active screen for fast voice/visual reference.",
            schema(
                required = emptyList(),
                "max_badges" to prop("integer", "Maximum numbered badges to display (1..48, default 24)")
            )
        ),
        tool(
            "show_holo_hud",
            "Display an Iron-Man transparent glassmorphic HUD over the phone screen with stats, titles, callout rings, Bezier leader arrows, and step-by-step animated explanations (strictly zero-eval JSON).",
            schema(
                required = listOf("json"),
                "json" to prop("string", "HoloDossier JSON: {code, title, subtitle, summary, is_screen, stats:[{label,value,tone}], beats:[{say,marks:[{kind,x,y,x2,y2,w,h,r,title,detail,tone}]}]}")
            )
        ),

        // --- Real-Time Voice & Chat Bridge ---
        tool(
            "poll_user_messages",
            "Retrieve queued user messages sent from Skydive Direct Chat or Voice Mode.",
            schema(
                required = emptyList(),
                "clear" to prop("boolean", "Clear returned messages from queue (default true)")
            )
        ),
        tool(
            "poll_voice_commands",
            "Alias for poll_user_messages returning queued Voice Mode and Direct Chat requests.",
            schema(
                required = emptyList(),
                "clear" to prop("boolean", "Clear returned messages from queue (default true)")
            )
        ),
        tool(
            "wait_for_user_message",
            "Long-poll waiting for the next user voice or chat message — wakes in <5ms the instant the user speaks or sends a message.",
            schema(
                required = emptyList(),
                "timeout_ms" to prop("integer", "Max wait time in ms (50..60000, default 25000)"),
                "clear" to prop("boolean", "Clear returned messages from queue (default true)")
            )
        ),
        tool(
            "send_reply",
            "Send a calm, concise reply back into Skydive Chat, optionally speak it aloud, and optionally show an image on display.",
            schema(
                required = listOf("text"),
                "text" to prop("string", "Reply text shown to the user"),
                "speak" to prop("boolean", "Also speak this reply via VoiceAssistantEngine (default false)"),
                "image_url" to prop("string", "Optional HTTPS image URL to display directly on screen"),
                "image_path" to prop("string", "Optional local image file path to display directly on screen"),
                "image_base64" to prop("string", "Optional base64 PNG/JPEG image to display directly on screen"),
                "image_title" to prop("string", "Optional title for the image card"),
                "image_caption" to prop("string", "Optional short caption for the image")
            )
        ),
        tool(
            "show_image",
            "Display a generated or fetched image directly on the user's phone screen (in Chat and on the floating Glass HUD overlay).",
            schema(
                required = emptyList(),
                "image_url" to prop("string", "HTTPS URL of the image"),
                "image_path" to prop("string", "Local absolute file path of the image"),
                "image_base64" to prop("string", "Base64-encoded PNG/JPEG image data"),
                "title" to prop("string", "Card title (default: 'Your image is here')"),
                "caption" to prop("string", "Short description of the image"),
                "text" to prop("string", "Optional companion reply text"),
                "speak" to prop("boolean", "Speak confirmation aloud (default true)")
            )
        ),
        tool(
            "capture_photo",
            "Open the Camera app and optionally tap the shutter button automatically (and optionally set the captured photo as wallpaper).",
            schema(
                required = emptyList(),
                "set_wallpaper" to prop("boolean", "Also apply the captured photo as wallpaper once saved (default false)")
            )
        ),
        tool(
            "set_wallpaper",
            "Set a local photo (or latest Gallery photo if omitted) as Home, Lock, or Both wallpapers.",
            schema(
                required = emptyList(),
                "path" to prop("string", "Optional local path or content:// URI"),
                "target" to prop("string", "home, lock, or both (default both)")
            )
        ),
        tool(
            "send_email",
            "Open the user's email app with a pre-filled draft ready for review and sending.",
            schema(
                required = emptyList(),
                "to" to prop("string", "Recipient email address"),
                "subject" to prop("string", "Email subject line"),
                "body" to prop("string", "Email body text")
            )
        ),
        tool(
            "speak",
            "Speak a concise, friendly phrase aloud through Skydive's TTS provider.",
            schema(
                required = listOf("text"),
                "text" to prop("string", "Utterance to speak aloud")
            )
        ),

        // --- Full On-Device Agent Memory (AntiGem-style Markdown + ranking + undo) ---
        tool(
            "memory_list",
            "List all saved named agent memories (always-on and smart-ranked passive entries).",
            emptySchema()
        ),
        tool(
            "memory_save",
            "Create or update a named Markdown memory entry ('always' pinned or 'passive' smart-ranked). Never stores passwords/OTPs/keys.",
            schema(
                required = listOf("name", "text"),
                "name" to prop("string", "Short topic name, e.g. 'preferred-tone'"),
                "text" to prop("string", "Memory content to persist"),
                "mode" to propEnum("string", listOf("always", "passive"), "always = inject in every turn; passive = rank by relevance"),
                "description" to prop("string", "One-line summary for ranking and display")
            )
        ),
        tool(
            "memory_delete",
            "Delete a saved memory by id ('global/x.md'), name, or matching query.",
            schema(
                required = listOf("id_or_query"),
                "id_or_query" to prop("string", "Memory id, file name, or keyword")
            )
        ),
        tool(
            "memory_search",
            "Rank saved memories and optionally search opt-in past chat history.",
            schema(
                required = listOf("query"),
                "query" to prop("string", "Search query"),
                "include_history" to prop("boolean", "Also search cleaned past chat archive (default true)")
            )
        ),
        tool(
            "memory_undo",
            "Undo the most recent AI-saved/updated/deleted memory block change.",
            emptySchema()
        ),
        // --- Kill-Switch & SoloDive-Inspired Control Timeline ---
        tool(
            "get_execution_timeline",
            "Returns the bounded session-only execution receipt timeline (owner, route, status, timestamps — zero prompts or secrets).",
            schema(
                required = emptyList(),
                "limit" to prop("integer", "Max recent runs to return (1..24, default 10)")
            )
        ),
        tool(
            "teach_outline",
            "Draws a calm, click-through passive outline around a node_id or screen box to guide the user visually without clicking or typing.",
            schema(
                required = emptyList(),
                "node_id" to prop("string", "Node ID from get_ui_tree, e.g. '#P4'"),
                "left" to prop("number", "Left pixel coordinate"),
                "top" to prop("number", "Top pixel coordinate"),
                "right" to prop("number", "Right pixel coordinate"),
                "bottom" to prop("number", "Bottom pixel coordinate"),
                "label" to prop("string", "Short helpful guidance label"),
                "duration_ms" to prop("integer", "Auto-expire lifetime in ms (750..5000, default 2500)")
            )
        ),
        tool(
            "attach_visual_lesson_media",
            "Attaches a Google Flow transparent PNG (data:image/png;base64,...) or HTTPS explanation video URL directly into a card of the active VisualLessonPanel on the phone.",
            schema(
                required = emptyList(),
                "lesson_id" to prop("string", "Target lesson id (optional)"),
                "card_badge" to prop("string", "Target card badge e.g. 'A', 'Z', '1'"),
                "index" to prop("integer", "Optional 0-based card index"),
                "image_data_uri" to prop("string", "Base64 PNG/WebP/JPEG data URI (transparent PNG preferred)"),
                "video_url" to prop("string", "Optional https:// explanation video URL"),
                "status" to prop("string", "Optional short status pill text")
            )
        ),
        tool(
            "select_screen_item",
            "Selects and taps the Nth visible result, video card, or list item on screen (1-based index: 1 = first result, 2 = second result, etc.) for natural ordinal follow-ups.",
            schema(
                required = listOf("index"),
                "index" to prop("integer", "1-based item index to open/play (1..10)"),
                "filter_type" to prop("string", "Optional filter hint ('video', 'result', 'any')")
            )
        ),
        tool(
            "automation_status",
            "Returns edition (play_safe vs full_automation_sideload), all 8 per-feature opt-in automation toggles, scroll/reels timing settings, and live running state.",
            emptySchema()
        ),
        tool(
            "set_automation_feature",
            "Enable or disable one of the 8 opt-in automation toggles (screen_control, auto_scroll, reels_automation, messenger_automation, notification_replies, floating_overlay_hud, direct_calls_sms, auto_skip_ads) or update timing settings.",
            schema(
                required = listOf("feature", "enabled"),
                "feature" to prop("string", "Feature key (e.g. auto_scroll, reels_automation, messenger_automation, notification_replies, floating_overlay_hud, direct_calls_sms, auto_skip_ads, screen_control)"),
                "enabled" to prop("boolean", "true to enable, false to disable")
            )
        ),
        tool(
            "auto_scroll",
            "Start or stop continuous automatic scrolling in any direction (down, up, left, right) at a configurable interval.",
            schema(
                required = listOf("enable"),
                "enable" to prop("boolean", "true to start auto-scrolling, false to stop"),
                "direction" to propEnum("string", listOf("down", "up", "left", "right"), "Scroll direction (default down)"),
                "interval_ms" to prop("integer", "Delay between swipes in ms (700..12000, default saved value)")
            )
        ),
        tool("scroll_and_open_item", "Find a visible title and tap it, scrolling if needed.",
            schema(required = listOf("query"), "query" to prop("string", "Title"),
                "direction" to prop("string", "up or down"), "max_scrolls" to prop("integer", "0 to 10"))),
        tool(
            "reels_autoscroll",
            "Control Instagram Reels, Instagram Lite, TikTok, YouTube Shorts, or Facebook Reels hands-free pilot: start (playback completion only), stop, next, or prev.",
            schema(
                required = emptyList(),
                "enable" to prop("boolean", "true to start, false to stop (ignored when action is next/prev)"),
                "action" to propEnum("string", listOf("start", "stop", "next", "prev"), "Optional explicit action"),
                "app_name" to prop("string", "instagram, instagram lite, tiktok, youtube, or facebook"),
                "auto_loop" to prop("boolean", "Keep advancing continuously (default true)")
            )
        ),
        tool(
            "social_inbox_sweep",
            "Sweep unread notifications & social app inboxes (WhatsApp, Messenger, Instagram, TikTok, Gmail) — falls back cleanly to Notification Reader or play-safe status.",
            schema(
                required = emptyList(),
                "apps" to prop("string", "Comma-separated apps (default: whatsapp,instagram,messenger,tiktok,gmail)")
            )
        ),
        tool(
            "reply_notification",
            "Reply inline to an active notification via Android RemoteInput (requires confirmed=true & Notification Replies toggle).",
            schema(
                required = listOf("sender", "reply_text"),
                "app" to prop("string", "Optional app filter (whatsapp, messenger, instagram, telegram, sms)"),
                "sender" to prop("string", "Sender name from active notification"),
                "reply_text" to prop("string", "Reply message text"),
                "confirmed" to prop("boolean", "Must be true to send immediately")
            )
        ),
        tool(
            "messenger_message",
            "Message a friend inside Messenger, Instagram, Instagram Lite, WhatsApp, Telegram, or SMS (uses SmartTaskPilot when enabled, or safe share/draft fallback in Play-Safe mode).",
            schema(
                required = listOf("app_name", "recipient", "message"),
                "app_name" to prop("string", "messenger, instagram, instagram lite, whatsapp, telegram, or sms"),
                "recipient" to prop("string", "Contact name or phone number"),
                "message" to prop("string", "Message text to draft or send"),
                "confirmed" to prop("boolean", "Set true only after user explicitly confirms sending")
            )
        ),
        tool(
            "learn_mistake_rule",
            "Persist a correction rule so a wrong target is permanently vetoed and redirected to the preferred target.",
            schema(
                required = listOf("app_package", "user_goal", "wrong_target"),
                "app_package" to prop("string", "Android package or *"),
                "user_goal" to prop("string", "User intent or goal"),
                "wrong_target" to prop("string", "Wrong label or #resource_id to veto"),
                "correct_target" to prop("string", "Preferred target label or #resource_id"),
                "rule_summary" to prop("string", "Human-readable summary")
            )
        ),
        tool(
            "stop",
            "Emergency manual takeover: immediately bumps epoch_id, aborts any running batch, clears overlays, and switches mode to 'pause'.",
            emptySchema()
        )
    )

    override fun listResources(): List<McpResourceDefinition> = listOf(
        McpResourceDefinition("skydive://status", "Phone Status", "Live Skydive mode, epoch_id, foreground package, and service health."),
        McpResourceDefinition("skydive://ui-tree", "Live UI Tree", "Compact opaque #P interactive node snapshot of the current screen."),
        McpResourceDefinition("skydive://logs", "Recent Activity", "Recent Skydive activity log entries."),
        McpResourceDefinition("skydive://macros", "Saved Macros", "Built-in and custom multi-step Skydive routines."),
        McpResourceDefinition("skydive://memory", "Agent Memory", "Named always-on and smart-ranked persistent Markdown memories."),
        McpResourceDefinition("skydive://notifications", "Active Notifications", "Live phone notifications captured by SkydiveNotificationService.")
    )

    override fun readResource(uri: String): String = when (uri) {
        "skydive://status" -> call("get_status", JsonObject(emptyMap())).payload.toString()
        "skydive://ui-tree", "skydive://ui_tree" -> call("get_ui_tree", JsonObject(emptyMap())).payload.toString()
        "skydive://macros" -> call("list_macros", JsonObject(emptyMap())).payload.toString()
        "skydive://memory" -> call("memory_list", JsonObject(emptyMap())).payload.toString()
        "skydive://notifications" -> call("get_notifications", JsonObject(emptyMap())).payload.toString()
        "skydive://logs" -> buildJsonObject {
            put("ok", true)
            put(
                "logs",
                buildJsonArray {
                    for (entry in McpState.logs.value) {
                        add(
                            buildJsonObject {
                                put("timestamp_ms", entry.timestampMs)
                                put("message", entry.message)
                            }
                        )
                    }
                }
            )
        }.toString()
        else -> throw ToolError("I couldn't find that resource ($uri).", "resource_not_found")
    }

    override fun listPrompts(): List<McpPromptDefinition> = listOf(
        McpPromptDefinition(
            name = "upload_latest_video",
            description = "Find the newest phone video and share it straight to YouTube upload using zero-click Intent + atomic batch text fill.",
            arguments = listOf(
                McpPromptArgument("title", "Optional video title to pre-fill", required = false),
                McpPromptArgument("description", "Optional video description", required = false)
            )
        ),
        McpPromptDefinition(
            name = "guide_user_on_screen",
            description = "Inspect the current screen and guide the user calmly step-by-step using Guide mode highlights and short voice cues.",
            arguments = listOf(
                McpPromptArgument("goal", "What the user wants to accomplish on screen", required = true)
            )
        ),
        McpPromptDefinition(
            name = "call_contact_safely",
            description = "Resolve a contact or saved alias (like 'father'), preview via dialer, and place the call only after explicit user confirmation.",
            arguments = listOf(
                McpPromptArgument("contact", "Contact name, alias, or number", required = true)
            )
        ),
        McpPromptDefinition(
            name = "send_whatsapp_safely",
            description = "Pre-fill a WhatsApp message via deep link and tap Send only after the user explicitly confirms.",
            arguments = listOf(
                McpPromptArgument("contact", "Recipient name or number", required = true),
                McpPromptArgument("message", "Message text", required = true)
            )
        ),
        McpPromptDefinition(
            name = "remove_latest_photo_bg",
            description = "Find the latest photo in MediaStore and remove its background offline using ML Kit Subject Segmentation.",
            arguments = emptyList()
        ),
        McpPromptDefinition(
            name = "extract_and_translate_screen",
            description = "Capture text on the current screen via offline bilingual OCR and summarize or translate it.",
            arguments = listOf(
                McpPromptArgument("target_language", "Language to summarize/translate into (default English)", required = false)
            )
        )
    )

    override fun getPrompt(name: String, arguments: JsonObject): List<McpPromptMessage> = when (name) {
        "upload_latest_video" -> {
            val title = arguments.optString("title") ?: "<ask user for title if not provided>"
            val desc = arguments.optString("description") ?: ""
            listOf(
                McpPromptMessage(
                    role = "user",
                    text = "Help me upload my latest video to YouTube fast and safely:\n" +
                        "1. Call list_media_files(kind='video', limit=3) to get the newest video's content_uri.\n" +
                        "2. Call share_media_to_app(content_uri=..., mime_type='video/mp4', target_package='com.google.android.youtube', title='$title').\n" +
                        "3. Call wait_for_screen(timeout_ms=2500) then get_ui_tree().\n" +
                        "4. Use run_batch with type_text to fill Title ('$title') and Description ('$desc') in one round-trip.\n" +
                        "5. STOP before tapping the final Upload/Publish button and ask me to confirm first."
                )
            )
        }
        "guide_user_on_screen" -> {
            val goal = arguments.optString("goal") ?: "complete the current task"
            listOf(
                McpPromptMessage(
                    role = "user",
                    text = "Switch to Guide mode via set_mode(mode='guide'), call get_ui_tree(), highlight the single next button with highlight_overlay, and tell me what to tap in one calm sentence using send_reply(text=..., speak=true). Goal: $goal."
                )
            )
        }
        "call_contact_safely" -> {
            val contact = arguments.optString("contact") ?: "my contact"
            listOf(
                McpPromptMessage(
                    role = "user",
                    text = "Call find_contact(query='$contact'). If unique, call call_contact(query_or_number='$contact', confirmed=false) to preview in the dialer and trigger the 1-tap confirmation sheet, then inform me via send_reply(text=..., speak=true)."
                )
            )
        }
        "send_whatsapp_safely" -> {
            val contact = arguments.optString("contact") ?: "my contact"
            val msg = arguments.optString("message") ?: ""
            listOf(
                McpPromptMessage(
                    role = "user",
                    text = "Call whatsapp_message(contact_or_number='$contact', message='$msg', send_now=true, confirmed=false) so Skydive pre-fills the chat and pops up the 1-tap confirmation sheet."
                )
            )
        }
        "remove_latest_photo_bg" -> listOf(
            McpPromptMessage(
                role = "user",
                text = "Call list_media_files(kind='image', limit=1) to grab the newest photo's content_uri, then run remove_background(input_path_or_uri=...) offline and tell me where the transparent PNG was saved via send_reply(text=..., speak=true)."
            )
        )
        "extract_and_translate_screen" -> {
            val lang = arguments.optString("target_language") ?: "English"
            listOf(
                McpPromptMessage(
                    role = "user",
                    text = "Call extract_screen_text(script='auto', copy_to_clipboard=true) to read all text visible on my phone screen, then summarize or translate it into $lang via send_reply(text=..., speak=true)."
                )
            )
        }
        else -> throw ToolError("I couldn't find a workflow prompt named '$name'.", "prompt_not_found")
    }

    // Scope the lease to the initiating coroutine, never to an unrelated MCP request.
    private val turnLease = ThreadLocal<ai.skydive.agent.control.ExecutionLease?>()
    internal suspend fun <T> withinTurn(lease: ai.skydive.agent.control.ExecutionLease?, block: suspend () -> T): T =
        kotlinx.coroutines.withContext(turnLease.asContextElement(lease)) { block() }

    override fun call(name: String, arguments: JsonObject): McpToolCallResult {
        McpState.touchAgentActivity()
        val parent = turnLease.get()
        val mutation = name in GATED_MCP_MUTATION_TOOLS
        if (mutation && parent != null && !ai.skydive.agent.control.ExecutionControlGate.ownsTurn(parent)) {
            return McpToolCallResult(payload = buildJsonObject {
                put("ok", false)
                put("code", "turn_expired")
                put("error", "This action was paused or replaced by a newer request.")
            }, isError = true)
        }
        val needsLease = mutation && parent == null && inMcpToolScope.get() != true
        var lease: ai.skydive.agent.control.ExecutionLease? = null
        if (needsLease) {
            val gate = ai.skydive.agent.control.ExecutionControlGate
            lease = gate.beginRun(
                owner = ai.skydive.agent.control.ExecutionOwner.MCP_TOOL,
                route = ai.skydive.agent.control.ExecutionRoute.MCP_DIRECT,
                preemptPrevious = false,
                ignoreUserPause = false
            )
            if (lease == null) {
                val snap = gate.timeline.value
                val code = when {
                    snap.userPaused -> "execution_paused"
                    snap.unresolvedCount > 0 -> "execution_unresolved"
                    else -> "execution_busy"
                }
                return McpToolCallResult(
                    payload = buildJsonObject {
                        put("ok", false)
                        put("code", code)
                        put("error", snap.blockMessage() ?: "Another action is currently running.")
                        put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                    },
                    isError = true
                )
            }
            gate.markAttempt(lease, name)
            inMcpToolScope.set(true)
        }
        return try {
            val payload = dispatchTool(name, arguments)
            val ok = payload["ok"]?.jsonPrimitive?.booleanOrNull != false
            lease?.let {
                if (ok) ai.skydive.agent.control.ExecutionControlGate.finishCompleted(it, name)
                else ai.skydive.agent.control.ExecutionControlGate.finishBlocked(it, name)
            }
            McpToolCallResult(payload = payload, isError = !ok)
        } catch (e: ToolError) {
            lease?.let { ai.skydive.agent.control.ExecutionControlGate.finishBlocked(it, e.code) }
            McpToolCallResult(
                payload = buildJsonObject {
                    put("ok", false)
                    put("code", e.code)
                    put("error", e.message ?: "That action couldn't be completed right now.")
                    put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                },
                isError = true
            )
        } catch (e: SecurityException) {
            lease?.let { ai.skydive.agent.control.ExecutionControlGate.finishBlocked(it, "security") }
            McpToolCallResult(
                payload = buildJsonObject {
                    put("ok", false)
                    put("code", "permission_or_safety_blocked")
                    put("error", e.message ?: "That action is blocked for your safety.")
                    put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                },
                isError = true
            )
        } catch (e: IllegalArgumentException) {
            lease?.let { ai.skydive.agent.control.ExecutionControlGate.finishBlocked(it, "invalid_arg") }
            McpToolCallResult(
                payload = buildJsonObject {
                    put("ok", false)
                    put("code", "invalid_argument")
                    put("error", e.message ?: "One of the values wasn't valid.")
                    put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                },
                isError = true
            )
        } catch (e: IllegalStateException) {
            lease?.let { ai.skydive.agent.control.ExecutionControlGate.finishBlocked(it, "unavailable") }
            McpToolCallResult(
                payload = buildJsonObject {
                    put("ok", false)
                    put("code", "unavailable_state")
                    put("error", e.message ?: "That feature isn't ready yet.")
                    put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                },
                isError = true
            )
        } catch (_: Throwable) {
            lease?.let { ai.skydive.agent.control.ExecutionControlGate.finishBlocked(it, "internal_error") }
            McpToolCallResult(
                payload = buildJsonObject {
                    put("ok", false)
                    put("code", "internal_error")
                    put("error", "Something went wrong while doing that — please try again.")
                    put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                },
                isError = true
            )
        } finally {
            if (needsLease) {
                inMcpToolScope.set(false)
            }
        }
    }

    private fun dispatchTool(name: String, args: JsonObject): JsonObject {
        if (JarvisPolicy.sleeping) return buildJsonObject { put("ok", false); put("jarvis_sleep", true) }
        val generation = args.optString("request_generation")
        if (generation != null && generation != McpState.generation) {
            throw ToolError("Request canceled.", "canceled")
        }
        if (name !in setOf("stop", "get_status", "send_reply", "speak", "poll_user_messages",
                "poll_voice_commands", "wait_for_user_message", "set_mode", "clear_overlay") &&
            JarvisPolicy.protected(context, SkydiveAccessibilityService.foregroundPackage())) {
            throw ToolError("Private app active. Return home to continue.", "private_app")
        }
        return when (name) {

        "get_status" -> handleGetStatus()
        "set_mode" -> handleSetMode(args)
        "get_device_state" -> handleGetDeviceState()
        "get_ui_tree" -> handleGetUiTree(args)
        "tap" -> handleTap(args)
        "tap_text" -> handleTapText(args)
        "long_press" -> handleLongPress(args)
        "double_tap" -> handleDoubleTap(args)
        "pinch_zoom" -> handlePinchZoom(args)
        "wait_for_screen" -> handleWaitForScreen(args)
        "wait_for_text" -> handleWaitForText(args)
        "swipe" -> handleSwipe(args)
        "drag_step" -> handleDragStep(args)
        "scroll_and_open_item" -> {
            requireActMode()
            val direction = args.optString("direction") ?: "down"
            if (direction !in listOf("up", "down")) throw ToolError("Choose up or down", "invalid_argument")
            val result = requireAccessibility().scrollAndOpenItem(args.reqString("query"), direction, args.optInt("max_scrolls", 6))
            if (!result.ok) throw ToolError(result.detail, "item_not_found")
            buildJsonObject { put("ok", true); put("detail", result.detail) }
        }
        "scroll" -> handleScroll(args)
        "type_text" -> handleTypeText(args)
        "paste_text" -> handlePasteText(args)
        "global_action" -> handleGlobalAction(args)
        "window_control" -> handleWindowControl(args)
        "list_windows" -> handleListWindows()
        "youtube_search" -> handleYouTubeSearch(args)
        "open_url" -> handleOpenUrl(args)
        "skip_ad" -> handleSkipAd()
        "set_auto_skip_ads" -> handleSetAutoSkipAds(args)
        "capture_screen" -> handleCaptureScreen(args)
        "extract_screen_text" -> handleExtractScreenText(args)
        "ocr_image" -> handleOcrImage(args)
        "open_app" -> handleOpenApp(args)
        "list_installed_apps" -> handleListInstalledApps(args)
        "run_batch" -> handleRunBatch(args)
        "find_contact" -> handleFindContact(args)
        "save_alias" -> handleSaveAlias(args)
        "call_contact" -> handleCallContact(args)
        "whatsapp_message" -> handleWhatsAppMessage(args)
        "send_sms" -> handleSendSms(args)
        "get_notifications" -> handleGetNotifications(args)
        "set_flashlight" -> handleSetFlashlight(args)
        "set_timer" -> handleSetTimer(args)
        "set_alarm" -> handleSetAlarm(args)
        "set_volume" -> handleSetVolume(args)
        "set_brightness" -> handleSetBrightness(args)
        "set_screen_timeout" -> handleSetScreenTimeout(args)
        "set_auto_rotate" -> handleSetAutoRotate(args)
        "set_dnd" -> handleSetDnd(args)
        "open_system_panel" -> handleOpenSystemPanel(args)
        "play_music" -> handlePlayMusic(args)
        "media_control" -> handleMediaControl(args)
        "get_clipboard" -> handleGetClipboard()
        "set_clipboard" -> handleSetClipboard(args)
        "list_macros" -> handleListMacros()
        "run_macro" -> handleRunMacro(args)
        "save_macro" -> handleSaveMacro(args)
        "delete_macro" -> handleDeleteMacro(args)
        "list_files" -> handleListFiles(args)
        "search_files" -> handleSearchFiles(args)
        "get_file_info" -> handleGetFileInfo(args)
        "read_text_file" -> handleReadTextFile(args)
        "list_media_files" -> handleListMediaFiles(args)
        "create_folder" -> handleCreateFolder(args)
        "copy_file" -> handleCopyFile(args)
        "move_file" -> handleMoveFile(args)
        "rename_file" -> handleRenameFile(args)
        "delete_file" -> handleDeleteFile(args)
        "list_trash" -> handleListTrash()
        "restore_trashed_file" -> handleRestoreTrashedFile(args)
        "share_media_to_app" -> handleShareMediaToApp(args)
        "remove_background" -> handleRemoveBackground(args)
        "highlight_overlay" -> handleHighlightOverlay(args)
        "tap_normalized" -> handleTapNormalized(args)
        "draw_visual_ink" -> handleDrawVisualInk(args)
        "show_numbered_badges" -> handleShowNumberedBadges(args)
        "show_holo_hud" -> {
            val rawJson = args["json"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val dossier = ai.skydive.agent.overlay.HoloSceneParser.parseDossierJson(rawJson)
                ?: throw ToolError("Could not parse holographic HUD JSON payload.", "invalid_args")
            McpState.setHoloDossier(dossier)
            buildJsonObject {
                put("ok", true)
                put("title", dossier.title)
                put("beats", dossier.beats.size)
            }
        }
        "clear_overlay" -> {
            McpState.setHighlight(null)
            McpState.clearHoloDossier()
            buildJsonObject {
                put("ok", true)
                put("epoch_id", SkydiveAccessibilityService.currentEpoch())
            }
        }
        "poll_user_messages", "poll_voice_commands" -> handlePollUserMessages(args)
        "wait_for_user_message" -> handleWaitForUserMessage(args)
        "send_reply" -> handleSendReply(args)
        "show_image" -> handleShowImage(args)
        "capture_photo" -> handleCapturePhoto(args)
        "set_wallpaper" -> handleSetWallpaper(args)
        "send_email" -> handleSendEmail(args)
        "speak" -> handleSpeak(args)
        "memory_list" -> handleMemoryList()
        "memory_save" -> handleMemorySave(args)
        "memory_delete" -> handleMemoryDelete(args)
        "memory_search" -> handleMemorySearch(args)
        "memory_undo" -> handleMemoryUndo()
        "get_execution_timeline" -> handleGetExecutionTimeline(args)
        "select_screen_item" -> handleSelectScreenItem(args)
        "teach_outline" -> handleTeachOutline(args)
        "attach_visual_lesson_media" -> {
            val attached = ai.skydive.agent.education.VisualLessonState.attachMedia(
                lessonId = args.optString("lesson_id").orEmpty(),
                cardBadge = args.optString("card_badge").orEmpty(),
                cardIndex = args.optInt("index", -1).takeIf { it >= 0 },
                imageDataUri = args.optString("image_data_uri").orEmpty(),
                videoUrl = args.optString("video_url").orEmpty(),
                status = args.optString("status").orEmpty()
            )
            buildJsonObject {
                put("ok", attached)
                put("status", if (attached) "visual_media_attached" else "lesson_or_media_invalid")
            }
        }
        "automation_status" -> handleAutomationStatus()
        "set_automation_feature" -> handleSetAutomationFeature(args)
        "auto_scroll" -> handleAutoScroll(args)
        "reels_autoscroll" -> handleReelsAutoScroll(args)
        "social_inbox_sweep" -> handleSocialInboxSweep(args)
        "reply_notification" -> handleReplyNotification(args)
        "messenger_message" -> handleMessengerMessage(args)
        "learn_mistake_rule" -> {
            val rule = ai.skydive.agent.automation.MistakeRuleEngine.saveRule(
                appPackage = args.optString("app_package").orEmpty().ifBlank {
                    SkydiveAccessibilityService.foregroundPackage()
                },
                userGoal = args.optString("user_goal").orEmpty().ifBlank { "*" },
                wrongTarget = args.optString("wrong_target").orEmpty(),
                correctTarget = args.optString("correct_target").orEmpty(),
                ruleSummary = args.optString("rule_summary").orEmpty()
            )
            buildJsonObject {
                put("ok", true)
                put("status", "learned")
                put("summary", rule.ruleSummary)
            }
        }
        "stop" -> handleStop()
        else -> throw ToolError("I don't recognize the action '$name'.", "unknown_tool")
    }

    }

    private fun handleGetStatus(): JsonObject {
        val (w, h) = SkydiveAccessibilityService.screenSize(context)
        val a11yReady = SkydiveAccessibilityService.instance != null
        val a11ySettingEnabled = runCatching {
            ai.skydive.agent.permissions.PermissionChecker.isAccessibilityEnabled(context)
        }.getOrDefault(false)
        val overlayReady = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val allFilesReady = runCatching { MediaAndFileHub.hasAllFilesAccess() }.getOrDefault(false)
        val notifReady = runCatching { SkydiveNotificationService.isEnabled(context) }.getOrDefault(false)

        return buildJsonObject {
            put("ok", true)
            put("version", ai.skydive.agent.BuildConfig.VERSION_NAME)
            put("mode", McpState.mode.value.wireValue)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
            put("foreground_package", SkydiveAccessibilityService.foregroundPackage())
            put("screen_width", w)
            put("screen_height", h)
            put("accessibility_connected", a11yReady)
            put("accessibility_setting_enabled", a11ySettingEnabled)
            put("overlay_permitted", overlayReady)
            put("all_files_permitted", allFilesReady)
            put("notification_reader_enabled", notifReady)
            put("auto_skip_ads", SkydiveAccessibilityService.autoSkipAdsEnabled)
            put("ads_skipped_count", SkydiveAccessibilityService.adsSkippedCount.get())
            put("flashlight_on", SystemSettingsHub.isFlashlightOn(context))
            put("app_in_foreground", McpState.appInForeground.value)
            put("server_port", AgentPrefs.getPort(context))
            put("active_listeners", McpState.activeListenerCount.value)
            put("tts_ready", McpState.isTtsReady())
            put("agent_connected", McpState.agentConnected.value)
            put("agent_last_seen_ms", McpState.lastSeenMs.value)
            put("last_latency_ms", McpState.lastRequestLatencyMs.value)
            McpState.lastServerError.value?.let { put("last_server_error", it) }
            put("pending_user_messages", McpState.pendingUserMessages.value.size)
            val snap = ai.skydive.agent.control.ExecutionControlGate.timeline.value
            put("execution_user_paused", snap.userPaused)
            put("execution_unresolved_count", snap.unresolvedCount)
            snap.activeOwner?.let { put("execution_active_owner", it.name.lowercase(Locale.US)) }
            put("one_task_model_override", ai.skydive.agent.control.ExecutionControlGate.peekOneTaskModel().id)
        }
    }

    private fun handleSetMode(args: JsonObject): JsonObject {
        val raw = args.reqString("mode")
        val next = when (raw.lowercase(Locale.US)) {
            "guide" -> AgentMode.GUIDE
            "act" -> AgentMode.ACT
            "pause" -> AgentMode.PAUSE
            else -> throw ToolError("Please choose guide, act, or pause mode.", "invalid_argument")
        }
        McpState.setMode(next)
        AgentPrefs.setMode(context, next)
        if (next == AgentMode.PAUSE) {
            SkydiveAccessibilityService.bumpEpoch("set_mode_pause", isUserTakeover = true)
            ai.skydive.agent.control.ExecutionControlGate.pauseByUserTakeover("set_mode_pause")
            McpState.setHighlight(null)
            McpState.setCaption("Paused — it's all yours")
        } else {
            ai.skydive.agent.control.ExecutionControlGate.resumeAfterUserConfirmation(
                userConfirmed = true,
                acknowledgeUnresolved = true
            )
            McpState.setCaption(
                if (next == AgentMode.GUIDE) "Guide mode — highlights only" else "Ready to help"
            )
        }
        McpState.appendLog("Mode -> ${next.wireValue}")
        return buildJsonObject {
            put("ok", true)
            put("mode", next.wireValue)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleGetDeviceState(): JsonObject {
        val snap = SystemSettingsHub.getDeviceState(context)
        return buildJsonObject {
            put("ok", true)
            put("battery_percent", snap.batteryPercent)
            put("is_charging", snap.isCharging)
            put("wifi_connected", snap.wifiConnected)
            put("network_connected", snap.networkConnected)
            put("media_volume_percent", snap.mediaVolumePercent)
            put("brightness_percent", snap.brightnessPercent)
            put("auto_brightness", snap.autoBrightness)
            put("dnd_enabled", snap.dndEnabled)
            put("flashlight_on", snap.flashlightOn)
            put("ads_skipped_count", SkydiveAccessibilityService.adsSkippedCount.get())
            put("foreground_package", snap.foregroundPackage)
            put("free_storage_bytes", snap.freeStorageBytes)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleGetUiTree(args: JsonObject): JsonObject {
        val svc = requireAccessibility()
        val maxNodes = args.optInt("max_nodes", 90).coerceIn(1, 120)
        val tree = svc.captureUiTree(maxNodes)
        ai.skydive.agent.brain.JarvisContextMemory.extractRankedItemsFromNodes(
            nodes = tree.nodes,
            foregroundPkg = tree.foregroundPackage,
            screenW = tree.screenWidth,
            screenH = tree.screenHeight
        )

        return buildJsonObject {
            put("ok", true)
            put("epoch_id", tree.epochId)
            put("foreground_package", tree.foregroundPackage)
            put("screen_width", tree.screenWidth)
            put("screen_height", tree.screenHeight)
            put("captured_at_ms", tree.capturedAtMs)
            put("node_count", tree.nodes.size)
            put("compact_tree", svc.buildCompactTreeString(tree))
            put(
                "nodes",
                buildJsonArray {
                    for (n in tree.nodes) {
                        add(
                            buildJsonObject {
                                put("id", n.id)
                                if (n.label.isNotEmpty()) put("label", n.label)
                                if (n.hint.isNotEmpty()) put("hint", n.hint)
                                if (n.viewIdResourceName.isNotEmpty()) put("resource_id", n.viewIdResourceName)
                                put("class", n.className)
                                put(
                                    "bounds_px",
                                    buildJsonArray {
                                        add(JsonPrimitive(n.leftPx))
                                        add(JsonPrimitive(n.topPx))
                                        add(JsonPrimitive(n.rightPx))
                                        add(JsonPrimitive(n.bottomPx))
                                    }
                                )
                                put(
                                    "center_norm",
                                    buildJsonArray {
                                        add(JsonPrimitive(round3(n.normCenterX)))
                                        add(JsonPrimitive(round3(n.normCenterY)))
                                    }
                                )
                                put("clickable", n.clickable)
                                put("editable", n.editable)
                                put("scrollable", n.scrollable)
                                if (n.checked) put("checked", true)
                                if (n.focused) put("focused", true)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleTap(args: JsonObject): JsonObject {
        val nodeId = args.optString("node_id")
        val rawX = args.optFiniteFloat("x")
        val rawY = args.optFiniteFloat("y")
        val expectedEpoch = args.optLong("epoch_id")
        val rawLabel = args.optString("label").orEmpty()
        val label = rawLabel.takeIf { it.isNotBlank() }?.let {
            ai.skydive.agent.automation.MistakeRuleEngine.redirectQuery(SkydiveAccessibilityService.foregroundPackage(), it) ?: it
        }.orEmpty()

        val svc = SkydiveAccessibilityService.instance
        val nodeSnap = when {
            nodeId != null -> svc?.resolveCachedNode(nodeId)
            rawX != null && rawY != null ->
                svc?.captureUiTree(220)?.let { TapTarget.at(it.nodes, rawX, rawY, label) }
            else -> null
        }

        enforceSafetyGate(
            toolName = "tap",
            args = args,
            inspectedText = listOfNotNull(label, nodeSnap?.label, nodeSnap?.viewIdResourceName).joinToString(" ")
        )

        if (nodeId == null && nodeSnap == null && (rawX == null || rawY == null))
            throw ToolError("Provide either node_id or (x, y) coordinates to tap.", "invalid_argument")
        if (nodeId != null && (nodeSnap == null || !TapTarget.agrees(nodeSnap, label)))
            throw ToolError("The button and its label do not match. Read the screen again.", "changed_target")
        if (rawX != null && rawY != null) {
            val (w, h) = SkydiveAccessibilityService.screenSize(context)
            if (rawX !in 0f..<w.toFloat() || rawY !in 0f..<h.toFloat() ||
                nodeSnap != null && !TapTarget.contains(nodeSnap, rawX, rawY))
                throw ToolError("Coordinates do not match the target.", "invalid_argument")
        }

        val (clampedX, clampedY) = if (rawX != null && rawY != null) {
            clampCoords(rawX, rawY)
        } else {
            null to null
        }

        val highlight = when {
            nodeSnap != null -> OverlayHighlight(
                leftPx = nodeSnap.leftPx.toFloat(),
                topPx = nodeSnap.topPx.toFloat(),
                rightPx = nodeSnap.rightPx.toFloat(),
                bottomPx = nodeSnap.bottomPx.toFloat(),
                label = label.ifBlank { nodeSnap.label.ifBlank { "Target ${nodeSnap.id}" } },
                kind = "ripple",
                autoExpireMs = 650L
            )
            clampedX != null && clampedY != null -> OverlayHighlight(
                leftPx = (clampedX - 36f).coerceAtLeast(1f),
                topPx = (clampedY - 36f).coerceAtLeast(1f),
                rightPx = clampedX + 36f,
                bottomPx = clampedY + 36f,
                label = label.ifBlank { "Tap target" },
                pointerX = clampedX,
                pointerY = clampedY,
                kind = "ripple",
                autoExpireMs = 650L
            )
            else -> null
        }
        if (highlight != null &&
            (highlight.kind != "ripple" || !SkydiveAccessibilityService.isCursorOverlayAttached)
        ) {
            McpState.setHighlight(highlight)
        }

        val mode = McpState.mode.value
        if (mode == AgentMode.PAUSE) {
            throw ToolError("Screen control is paused. Resume to continue.", "paused")
        }
        if (mode == AgentMode.GUIDE) {
            McpState.setCaption(highlight?.label ?: "Highlighted target")
            return buildJsonObject {
                put("ok", true)
                put("mode", "guide")
                put("executed", false)
                put("detail", "Highlighted target only (Guide mode)")
                put("epoch_id", SkydiveAccessibilityService.currentEpoch())
            }
        }

        val activeSvc = requireAccessibility()
        val outcome = activeSvc.tapNodeOrPoint(
            nodeId,
            clampedX,
            clampedY,
            expectedEpoch,
            pinned = nodeSnap,
            requestedLabel = label.ifBlank { nodeSnap?.label },
            preApproved = isConfirmed(args) || !args.optString("approval_token").isNullOrBlank()
        )
        if (!outcome.ok) {
            throw ToolError(outcome.detail, "tap_failed")
        }
        McpState.setCaption(label.ifBlank { outcome.detail })
        McpState.appendLog("Tapped: ${outcome.detail}")
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleTapText(args: JsonObject): JsonObject {
        val rawText = args.reqString("text")
        val text = ai.skydive.agent.automation.MistakeRuleEngine.redirectQuery(
            SkydiveAccessibilityService.foregroundPackage(), rawText
        ) ?: rawText
        val exact = args.optBoolean("exact", false)
        val expectedEpoch = args.optLong("epoch_id")

        enforceSafetyGate("tap_text", args, text)

        val mode = McpState.mode.value
        if (mode == AgentMode.PAUSE) {
            throw ToolError("Screen control is paused. Resume to continue.", "paused")
        }

        val svc = requireAccessibility()
        val outcome = svc.tapByText(
            query = text,
            exact = exact,
            guideOnly = (mode == AgentMode.GUIDE),
            expectedEpoch = expectedEpoch
        )
        if (!outcome.ok) {
            throw ToolError(outcome.detail, "tap_text_failed")
        }
        McpState.setCaption(outcome.detail)
        McpState.appendLog("tap_text: ${outcome.detail}")
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleLongPress(args: JsonObject): JsonObject {
        requireActMode()
        val nodeId = args.optString("node_id")
        val text = args.optString("text")
        val rawX = args.optFiniteFloat("x")
        val rawY = args.optFiniteFloat("y")
        val durationMs = (args.optLong("duration_ms") ?: 650L).coerceIn(450L, 2000L)
        val expectedEpoch = args.optLong("epoch_id")

        enforceSafetyGate("long_press", args, text.orEmpty())
        val svc = requireAccessibility()
        val outcome = svc.longPress(nodeId, text, rawX, rawY, durationMs, expectedEpoch)
        if (!outcome.ok) throw ToolError(outcome.detail, "long_press_failed")
        McpState.setCaption(outcome.detail)
        McpState.appendLog(outcome.detail)
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleDoubleTap(args: JsonObject): JsonObject {
        requireActMode()
        val nodeId = args.optString("node_id")
        val rawX = args.optFiniteFloat("x")
        val rawY = args.optFiniteFloat("y")
        val expectedEpoch = args.optLong("epoch_id")

        val svc = requireAccessibility()
        val outcome = svc.doubleTap(nodeId, rawX, rawY, expectedEpoch)
        if (!outcome.ok) throw ToolError(outcome.detail, "double_tap_failed")
        McpState.setCaption(outcome.detail)
        McpState.appendLog(outcome.detail)
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handlePinchZoom(args: JsonObject): JsonObject {
        requireActMode()
        val scale = args.reqFiniteFloat("scale")
        val cx = args.optFiniteFloat("center_x")
        val cy = args.optFiniteFloat("center_y")
        val durationMs = (args.optLong("duration_ms") ?: 320L).coerceIn(180L, 800L)
        val expectedEpoch = args.optLong("epoch_id")

        val svc = requireAccessibility()
        val outcome = svc.pinchZoom(scale, cx, cy, durationMs, expectedEpoch)
        if (!outcome.ok) throw ToolError(outcome.detail, "pinch_failed")
        McpState.setCaption(outcome.detail)
        McpState.appendLog(outcome.detail)
        return buildJsonObject {
            put("ok", true)
            put("scale", scale)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleWaitForScreen(args: JsonObject): JsonObject {
        val timeout = (args.optLong("timeout_ms") ?: 1500L).coerceIn(50L, 10_000L)
        val startedNs = System.nanoTime()
        val changed = SkydiveAccessibilityService.instance?.waitForWindowChange(timeout) ?: false
        val elapsed = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        return buildJsonObject {
            put("ok", true)
            put("changed", changed)
            put("waited_ms", elapsed)
            put("foreground_package", SkydiveAccessibilityService.foregroundPackage())
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleWaitForText(args: JsonObject): JsonObject {
        val svc = requireAccessibility()
        val text = args.reqString("text")
        val exact = args.optBoolean("exact", false)
        val timeout = (args.optLong("timeout_ms") ?: 5000L).coerceIn(100L, 15_000L)
        val startedNs = System.nanoTime()
        val hit = svc.waitForText(text, exact, timeout)
        val elapsed = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        return buildJsonObject {
            put("ok", hit != null)
            put("found", hit != null)
            put("waited_ms", elapsed)
            if (hit != null) {
                put("node_id", hit.id)
                put("label", hit.label)
            }
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleSwipe(args: JsonObject): JsonObject {
        requireActMode()
        val (sx, sy) = clampCoords(args.reqFiniteFloat("start_x"), args.reqFiniteFloat("start_y"))
        val (ex, ey) = clampCoords(args.reqFiniteFloat("end_x"), args.reqFiniteFloat("end_y"))
        val durationMs = args.optLong("duration_ms") ?: 260L
        val expectedEpoch = args.optLong("epoch_id")

        val svc = requireAccessibility()
        val outcome = svc.swipe(sx, sy, ex, ey, durationMs, expectedEpoch)
        if (!outcome.ok) throw ToolError(outcome.detail, "swipe_failed")
        McpState.appendLog("Swiped screen")
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleScroll(args: JsonObject): JsonObject {
        requireActMode()
        val direction = args.reqString("direction")
        val expectedEpoch = args.optLong("epoch_id")

        val svc = requireAccessibility()
        val outcome = svc.scroll(direction, expectedEpoch)
        if (!outcome.ok) throw ToolError(outcome.detail, "scroll_failed")
        McpState.setCaption("Scrolling $direction…")
        McpState.appendLog("Scrolled $direction")
        return buildJsonObject {
            put("ok", true)
            put("direction", direction)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleTypeText(args: JsonObject): JsonObject {
        requireActMode()
        val text = args.reqString("text")
        val nodeId = args.optString("node_id")
        val submit = args.optBoolean("submit", false)
        val expectedEpoch = args.optLong("epoch_id")

        val svc = requireAccessibility()
        val nodeSnap = nodeId?.let { svc.resolveCachedNode(it) }
        if (nodeSnap?.password == true) {
            throw SecurityException("Blocked: Skydive never types into password, PIN, or OTP fields.")
        }
        enforceSafetyGate(
            toolName = "type_text",
            args = args,
            inspectedText = listOfNotNull(nodeSnap?.label, nodeSnap?.hint, nodeSnap?.viewIdResourceName, text).joinToString(" ")
        )

        if (nodeSnap != null) {
            McpState.setHighlight(
                OverlayHighlight(
                    leftPx = nodeSnap.leftPx.toFloat(),
                    topPx = nodeSnap.topPx.toFloat(),
                    rightPx = nodeSnap.rightPx.toFloat(),
                    bottomPx = nodeSnap.bottomPx.toFloat(),
                    label = "Filling field…"
                )
            )
        }

        val outcome = svc.typeText(nodeId, text, submit, expectedEpoch)
        McpState.setHighlight(null)
        if (!outcome.ok) throw ToolError(outcome.detail, "type_text_failed")
        McpState.setCaption("Filled text")
        McpState.appendLog("Typed ${text.length} chars (${outcome.method})")
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("length", text.length)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleDragStep(args: JsonObject): JsonObject {
        requireActMode()
        val phase = args.optString("phase")?.trim()?.lowercase(Locale.US).orEmpty()
        val gestureId = args.optLong("gesture_id") ?: throw ToolError("gesture_id is required.", "invalid_args")
        val svc = requireAccessibility()
        val outcome = when (phase) {
            "down" -> {
                val x = args.optFiniteFloat("x") ?: throw ToolError("x is required for down.", "invalid_args")
                val y = args.optFiniteFloat("y") ?: throw ToolError("y is required for down.", "invalid_args")
                val (cx, cy) = clampCoords(x, y)
                svc.beginDragHold(gestureId, cx, cy)
            }
            "move" -> {
                val x = args.optFiniteFloat("x") ?: throw ToolError("x is required for move.", "invalid_args")
                val y = args.optFiniteFloat("y") ?: throw ToolError("y is required for move.", "invalid_args")
                val (cx, cy) = clampCoords(x, y)
                svc.moveDragHold(gestureId, cx, cy)
            }
            "up" -> {
                val x = args.optFiniteFloat("x")
                val y = args.optFiniteFloat("y")
                val clamped = if (x != null && y != null) clampCoords(x, y) else null
                svc.releaseDragHold(gestureId, clamped?.first, clamped?.second)
            }
            "cancel" -> svc.cancelDragHold(gestureId)
            else -> throw ToolError("phase must be down, move, up, or cancel.", "invalid_args")
        }
        if (!outcome.ok) throw ToolError(outcome.detail, "drag_step_failed")
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("phase", phase)
            put("gesture_id", gestureId)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handlePasteText(args: JsonObject): JsonObject {
        requireActMode()
        val nodeId = args.optString("node_id")
        val expectedEpoch = args.optLong("epoch_id")
        val svc = requireAccessibility()
        val outcome = svc.pasteText(nodeId, expectedEpoch)
        if (!outcome.ok) throw ToolError(outcome.detail, "paste_failed")
        McpState.setCaption("Pasted from clipboard")
        McpState.appendLog("Pasted clipboard")
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleGlobalAction(args: JsonObject): JsonObject {
        requireActMode()
        val action = args.reqString("action")
        val expectedEpoch = args.optLong("epoch_id")
        val svc = requireAccessibility()
        val outcome = svc.performGlobal(action, expectedEpoch)
        if (!outcome.ok) throw ToolError(outcome.detail, "global_action_failed")
        McpState.setCaption(outcome.detail)
        McpState.appendLog("Navigation: $action")
        ActivityJournal.record(context, "nav", "Navigated $action")
        return buildJsonObject {
            put("ok", true)
            put("action", action)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleWindowControl(args: JsonObject): JsonObject {
        requireActMode()
        val action = args.reqString("action")
        val app = args.optString("app")
        val res = WindowControlHub.perform(context, action, app)
        if (!res.ok) throw ToolError(res.detail, "window_control_failed")
        McpState.setCaption(res.detail)
        McpState.appendLog("Window: ${res.detail}")
        return buildJsonObject {
            put("ok", true)
            put("action", res.action)
            put("detail", res.detail)
            put("active_package", res.activePackage)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleListWindows(): JsonObject {
        val wins = WindowControlHub.listWindows(context)
        return buildJsonObject {
            put("ok", true)
            put("count", wins.size)
            put(
                "windows",
                buildJsonArray {
                    for (w in wins) {
                        add(
                            buildJsonObject {
                                put("id", w.id)
                                put("title", w.title)
                                put("package", w.packageName)
                                put("type", w.type)
                                put("active", w.active)
                                put("focused", w.focused)
                                put(
                                    "bounds_px",
                                    buildJsonArray {
                                        add(JsonPrimitive(w.leftPx))
                                        add(JsonPrimitive(w.topPx))
                                        add(JsonPrimitive(w.rightPx))
                                        add(JsonPrimitive(w.bottomPx))
                                    }
                                )
                            }
                        )
                    }
                }
            )
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleOpenUrl(args: JsonObject): JsonObject {
        requireActMode()
        val url = args.reqString("url")
        val res = SystemSettingsHub.openUrl(context, url)
        if (!res.ok) throw ToolError(res.detail, "open_url_failed")
        McpState.setCaption(res.detail)
        McpState.appendLog(res.detail)
        ActivityJournal.record(context, "open_url", res.detail)
        return buildJsonObject {
            put("ok", true)
            put("url", url)
            put("detail", res.detail)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleOpenApp(args: JsonObject): JsonObject {
        requireActMode()
        val query = args.reqString("app")
        val pm = context.packageManager

        val exactIntent = pm.getLaunchIntentForPackage(query)
        if (exactIntent != null) {
            if (JarvisPolicy.protected(context, query)) throw ToolError("Private app blocked.", "private_app")
            SkydiveAccessibilityService.markExpectedTransition(query, 4200L)
            exactIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ai.skydive.agent.voice.LaunchAudioProtection.arm()
            runCatching { context.startActivity(exactIntent) }.onFailure {
                throw ToolError("Couldn't open '$query' right now.", "launch_failed")
            }
            McpState.setCaption("Opening $query…")
            McpState.appendLog("Opened $query")
            ActivityJournal.record(context, "open_app", "Opened $query", query)
            return buildJsonObject {
                put("ok", true)
                put("package", query)
                put("epoch_id", SkydiveAccessibilityService.currentEpoch())
            }
        }

        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
        val needle = query.trim().lowercase(Locale.US)

        val match = activities.distinctBy { it.activityInfo.packageName }.singleOrNull { ri ->
            ri.loadLabel(pm).toString().trim().lowercase(Locale.US) == needle
        } ?: activities.distinctBy { it.activityInfo.packageName }.singleOrNull { ri ->
            val lbl = ri.loadLabel(pm).toString().trim().lowercase(Locale.US)
            val pkg = ri.activityInfo.packageName.lowercase(Locale.US)
            lbl.startsWith(needle) || lbl.contains(needle) || pkg.contains(needle)
        } ?: throw ToolError("I couldn't find an app named '$query' on your phone.", "app_not_found")

        val resolvedPkg = match.activityInfo.packageName
        val resolvedLabel = match.loadLabel(pm).toString()
        if (JarvisPolicy.protected(context, resolvedPkg, resolvedLabel)) throw ToolError("Private app blocked.", "private_app")
        val launchIntent = pm.getLaunchIntentForPackage(resolvedPkg)
            ?: throw ToolError("'$resolvedLabel' doesn't have an openable home screen activity.", "app_not_launchable")

        SkydiveAccessibilityService.markExpectedTransition(resolvedPkg, 4200L)
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ai.skydive.agent.voice.LaunchAudioProtection.arm()
        runCatching { context.startActivity(launchIntent) }.onFailure {
            throw ToolError("Couldn't launch '$resolvedLabel' right now.", "launch_failed")
        }
        McpState.setCaption("Opening $resolvedLabel…")
        McpState.appendLog("Opened $resolvedLabel")
        ActivityJournal.record(context, "open_app", "Opened $resolvedLabel", resolvedPkg)

        return buildJsonObject {
            put("ok", true)
            put("app", resolvedLabel)
            put("package", resolvedPkg)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleListInstalledApps(args: JsonObject): JsonObject {
        val query = args.optString("query")?.lowercase(Locale.US)
        val limit = args.optInt("limit", 60).coerceIn(1, 200)
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            .map { ri ->
                ri.loadLabel(pm).toString().trim() to ri.activityInfo.packageName
            }
            .distinctBy { it.second }
            .filterNot { (lbl, pkg) -> JarvisPolicy.protected(context, pkg, lbl) }
            .filter { (lbl, pkg) ->
                query == null || lbl.lowercase(Locale.US).contains(query) || pkg.lowercase(Locale.US).contains(query)
            }
            .sortedBy { it.first.lowercase(Locale.US) }
            .take(limit)

        return buildJsonObject {
            put("ok", true)
            put("count", apps.size)
            put(
                "apps",
                buildJsonArray {
                    for ((label, pkg) in apps) {
                        add(
                            buildJsonObject {
                                put("label", label)
                                put("package", pkg)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleRunBatch(args: JsonObject): JsonObject {
        requireActMode()
        val batchStartNs = System.nanoTime()
        val stepsElement = args["steps"] as? JsonArray
            ?: throw ToolError("Please include a 'steps' array for run_batch.", "invalid_argument")
        if (stepsElement.isEmpty()) {
            throw ToolError("The 'steps' list can't be empty.", "invalid_argument")
        }
        if (stepsElement.size > MAX_BATCH_STEPS) {
            throw ToolError("run_batch supports up to $MAX_BATCH_STEPS steps at a time.", "invalid_argument")
        }

        val stopOnError = args.optBoolean("stop_on_error", true)
        val batchConfirmed = isConfirmed(args)
        var currentExpectedEpoch = args.optLong("epoch_id") ?: SkydiveAccessibilityService.currentEpoch()
        val initialTakeoverEpoch = SkydiveAccessibilityService.takeoverEpoch()

        val allowedBatchTools = setOf(
            "tap", "tap_text", "tap_normalized", "select_screen_item", "long_press", "double_tap",
            "pinch_zoom", "swipe", "scroll", "type_text", "paste_text", "global_action", "window_control",
            "open_app", "open_url", "share_media_to_app", "set_volume", "set_brightness",
            "set_flashlight", "set_dnd", "highlight_overlay", "clear_overlay",
            "wait_ms", "wait_for_change", "wait_for_screen", "wait_for_window_change", "wait_for_text"
        )

        val stepResults = ArrayList<JsonObject>(stepsElement.size)
        var aborted = false
        var abortReason: String? = null

        for ((index, rawStep) in stepsElement.withIndex()) {
            if (McpState.mode.value == AgentMode.PAUSE) {
                aborted = true
                abortReason = "Paused by user before step $index"
                break
            }
            if (SkydiveAccessibilityService.takeoverEpoch() != initialTakeoverEpoch) {
                aborted = true
                abortReason = "Stopped before step $index because you took back control"
                break
            }

            val stepObj = rawStep as? JsonObject
                ?: throw ToolError("Step $index must be a JSON object.", "invalid_argument")
            val stepTool = stepObj.reqString("tool")
            if (stepTool !in allowedBatchTools) {
                throw ToolError("Step $index uses '$stepTool', which isn't allowed inside run_batch.", "invalid_argument")
            }

            val baseArgs = stepObj["args"] as? JsonObject ?: JsonObject(emptyMap())
            val mergedArgs = buildJsonObject {
                for ((k, v) in baseArgs) put(k, v)
                if (!baseArgs.containsKey("epoch_id")) put("epoch_id", currentExpectedEpoch)
                // Never propagate blanket batchConfirmed onto sensitive sub-steps; require explicit per-step approval
            }

            val stepStartNs = System.nanoTime()
            val outcomeJson = try {
                when (stepTool) {
                    "wait_ms" -> {
                        val ms = (mergedArgs.optLong("ms") ?: mergedArgs.optLong("duration_ms") ?: 250L)
                            .coerceIn(0L, MAX_WAIT_MS)
                        val interrupted = sleepCheckingTakeover(ms, initialTakeoverEpoch)
                        if (interrupted) {
                            aborted = true
                            abortReason = "Stopped during wait at step $index"
                            break
                        }
                        buildJsonObject {
                            put("ok", true)
                            put("waited_ms", ms)
                            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                        }
                    }
                    "wait_for_change", "wait_for_screen", "wait_for_window_change" -> {
                        val timeout = (mergedArgs.optLong("timeout_ms") ?: 1200L).coerceIn(50L, MAX_WAIT_MS)
                        val changed = SkydiveAccessibilityService.instance?.waitForWindowChange(timeout) ?: false
                        buildJsonObject {
                            put("ok", true)
                            put("changed", changed)
                            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                        }
                    }
                    else -> dispatchTool(stepTool, mergedArgs)
                }
            } catch (e: ToolError) {
                val stepMs = ((System.nanoTime() - stepStartNs) / 1_000_000L).coerceAtLeast(0L)
                stepResults.add(
                    buildJsonObject {
                        put("step", index)
                        put("tool", stepTool)
                        put("ok", false)
                        put("duration_ms", stepMs)
                        put("error", e.message ?: "Step didn't finish.")
                    }
                )
                if (stopOnError) {
                    aborted = true
                    abortReason = "Step $index ($stepTool) couldn't finish: ${e.message}"
                    break
                }
                continue
            }

            val stepMs = ((System.nanoTime() - stepStartNs) / 1_000_000L).coerceAtLeast(0L)
            if (McpState.mode.value == AgentMode.PAUSE || SkydiveAccessibilityService.takeoverEpoch() != initialTakeoverEpoch) {
                stepResults.add(
                    buildJsonObject {
                        put("step", index)
                        put("tool", stepTool)
                        put("ok", true)
                        put("duration_ms", stepMs)
                        put("result", outcomeJson)
                    }
                )
                aborted = true
                abortReason = "Stopped right after step $index"
                break
            }
            currentExpectedEpoch = SkydiveAccessibilityService.currentEpoch()

            stepResults.add(
                buildJsonObject {
                    put("step", index)
                    put("tool", stepTool)
                    put("ok", true)
                    put("duration_ms", stepMs)
                    put("result", outcomeJson)
                }
            )
        }

        val totalMs = ((System.nanoTime() - batchStartNs) / 1_000_000L).coerceAtLeast(0L)
        return buildJsonObject {
            put("ok", !aborted)
            put("completed_steps", stepResults.size)
            put("total_steps", stepsElement.size)
            put("aborted", aborted)
            if (abortReason != null) put("abort_reason", abortReason)
            put("total_duration_ms", totalMs)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
            put("results", JsonArray(stepResults))
        }
    }

    private fun handleFindContact(args: JsonObject): JsonObject {
        val query = args.reqString("query")
        val limit = args.optInt("limit", 6)
        val matches = ContactsAndCommsHub.findContacts(context, query, limit)
        return buildJsonObject {
            put("ok", true)
            put("count", matches.size)
            put(
                "contacts",
                buildJsonArray {
                    for (m in matches) {
                        add(
                            buildJsonObject {
                                put("name", m.name)
                                put("number", m.number)
                                put("normalized_number", m.normalizedNumber)
                                put("matched_by", m.matchedBy)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleSaveAlias(args: JsonObject): JsonObject {
        val alias = args.reqString("alias")
        val contactName = (args.optString("contact_name") ?: args.optString("name")).orEmpty()
        val phoneNumber = (args.optString("phone_number") ?: args.optString("number")).orEmpty()
        val entry = ContactsAndCommsHub.saveAlias(context, alias, contactName, phoneNumber)
        McpState.appendLog("Saved alias: ${entry.alias} -> ${entry.contactName}")
        return buildJsonObject {
            put("ok", true)
            put("alias", entry.alias)
            put("contact_name", entry.contactName)
            put("phone_number", entry.phoneNumber)
            put("detail", "Got it — I'll remember ${entry.alias} as ${entry.contactName}.")
        }
    }

    private fun handleCallContact(args: JsonObject): JsonObject {
        val query = args.reqString("query_or_number")
        val confirmed = isConfirmed(args)
        val speakerphone = args["speakerphone"]?.jsonPrimitive?.booleanOrNull
            ?: AutomationSettings.isCallSpeakerphoneDefault(context)
        val res = ContactsAndCommsHub.callContact(context, query, confirmed, speakerphone)
        if (!res.ok) throw ToolError(res.detail, "call_failed")

        if (res.needsConfirmation && res.phoneNumber.isNotBlank()) {
            McpState.requestConfirmation(
                PendingConfirmation(
                    title = "Call ${res.contactName}?",
                    detail = res.phoneNumber,
                    confirmLabel = "Call Now",
                    isDestructive = false,
                    toolName = "call_contact",
                    confirmedArgs = buildJsonObject {
                        put("query_or_number", res.phoneNumber)
                        put("confirmed", true)
                    },
                    spokenPrompt = "Should I call ${res.contactName}?"
                )
            )
        }

        McpState.setCaption(res.detail)
        McpState.appendLog("Call: ${res.contactName} (confirmed=$confirmed)")
        return buildJsonObject {
            put("ok", true)
            put("needs_confirmation", res.needsConfirmation)
            put("contact", res.contactName)
            put("number", res.phoneNumber)
            if (res.prompt.isNotEmpty()) put("prompt", res.prompt)
            put("detail", res.detail)
            if (res.candidates.isNotEmpty()) {
                put(
                    "candidates",
                    buildJsonArray {
                        for (c in res.candidates) {
                            add(buildJsonObject { put("name", c.name); put("number", c.number) })
                        }
                    }
                )
            }
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleWhatsAppMessage(args: JsonObject): JsonObject {
        val contact = args.reqString("contact_or_number")
        val message = args.reqString("message")
        val sendNow = args.optBoolean("send_now", false)
        val confirmed = isConfirmed(args)

        if (sendNow && !confirmed) {
            val preview = ContactsAndCommsHub.whatsappMessage(context, contact, message, sendNow = true, confirmed = false)
            if (!preview.ok) throw ToolError(preview.detail, "whatsapp_failed")
            McpState.requestConfirmation(
                PendingConfirmation(
                    title = preview.prompt,
                    detail = "\"$message\"",
                    confirmLabel = "Send on WhatsApp",
                    isDestructive = false,
                    toolName = "whatsapp_message",
                    confirmedArgs = buildJsonObject {
                        put("contact_or_number", preview.phoneNumber ?: contact)
                        put("reviewed_recipient", preview.contactName)
                        put("message", message)
                        put("send_now", true)
                        put("confirmed", true)
                    },
                    spokenPrompt = preview.prompt
                )
            )
            return buildJsonObject {
                put("ok", true)
                put("needs_confirmation", true)
                put("sent", false)
                put("contact", preview.contactName)
                put("prompt", preview.prompt)
                put("detail", preview.detail)
                put("epoch_id", SkydiveAccessibilityService.currentEpoch())
            }
        }

        val res = ContactsAndCommsHub.whatsappMessage(context, contact, message, sendNow, confirmed, args.optString("reviewed_recipient"))
        if (!res.ok) throw ToolError(res.detail, "whatsapp_failed")
        McpState.setCaption(res.detail)
        McpState.appendLog("WhatsApp -> ${res.contactName} (sent=${res.sent})")
        return buildJsonObject {
            put("ok", true)
            put("needs_confirmation", res.needsConfirmation)
            put("sent", res.sent)
            put("contact", res.contactName)
            if (res.phoneNumber != null) put("number", res.phoneNumber)
            put("detail", res.detail)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleSendSms(args: JsonObject): JsonObject {
        val number = args.reqString("number")
        val message = args.reqString("message")
        val confirmed = isConfirmed(args)
        val res = ContactsAndCommsHub.sendSms(context, number, message, confirmed)
        if (!res.ok) throw ToolError(res.detail, "sms_failed")

        if (res.needsConfirmation) {
            McpState.requestConfirmation(
                PendingConfirmation(
                    title = res.prompt,
                    detail = "\"${res.message}\"",
                    confirmLabel = if (res.prompt.startsWith("Open")) "Open draft" else "Send SMS",
                    isDestructive = false,
                    toolName = "send_sms",
                    confirmedArgs = buildJsonObject {
                        put("number", res.phoneNumber)
                        put("message", res.message)
                        put("confirmed", true)
                    },
                    spokenPrompt = res.prompt
                )
            )
        }

        McpState.setCaption(res.detail)
        return buildJsonObject {
            put("ok", true)
            put("needs_confirmation", res.needsConfirmation)
            put("sent", res.sent)
            put("number", res.phoneNumber)
            if (res.prompt.isNotEmpty()) put("prompt", res.prompt)
            put("detail", res.detail)
        }
    }

    private fun handleGetNotifications(args: JsonObject): JsonObject {
        if (!AutomationSettings.isEnabled(context, AutomationFeature.NOTIFICATION_REPLIES)) {
            val dismissAll = args.optBoolean("dismiss_all", false)
            return buildJsonObject {
                put("ok", !dismissAll)
                put("status", if (AutomationSettings.isBuildSupported()) "disabled_by_user" else "play_safe_mode")
                put("listener_enabled", false)
                put("count", 0)
                put("notifications", JsonArray(emptyList()))
                put("note", if (AutomationSettings.isBuildSupported()) {
                    "Enable Notification Reading & Replies in Automation Studio."
                } else {
                    "Notification Reader is excluded from Play-Safe mode to comply with Google Play policy."
                })
            }
        }
        val enabled = SkydiveNotificationService.isEnabled(context)
        val dismissAll = args.optBoolean("dismiss_all", false)
        if (dismissAll) {
            if (!isConfirmed(args)) {
                throw ToolError("Please ask the user to confirm before clearing notifications (confirmed=true).", "confirmation_required")
            }
            val cleared = SkydiveNotificationService.dismissAllClearable()
            return buildJsonObject {
                put("ok", true)
                put("listener_enabled", enabled)
                put("dismissed_count", cleared)
                put("detail", "Cleared $cleared notifications.")
            }
        }

        val limit = args.optInt("limit", 15).coerceIn(1, 40)
        val appFilter = args.optString("app")
        val items = SkydiveNotificationService.getActiveSnapshots(context, limit, appFilter)
        return buildJsonObject {
            put("ok", true)
            put("listener_enabled", enabled)
            put("count", items.size)
            if (!enabled) {
                put("note", "Enable Notification Reader in Skydive Permissions to read incoming notifications live.")
            }
            put(
                "notifications",
                buildJsonArray {
                    for (n in items) {
                        add(
                            buildJsonObject {
                                put("app", n.appLabel)
                                put("package", n.packageName)
                                put("title", n.title)
                                put("text", n.text)
                                put("posted_at_ms", n.postedAtMs)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleSetFlashlight(args: JsonObject): JsonObject {
        val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
        val res = SystemSettingsHub.setFlashlight(context, enabled)
        if (!res.ok) throw ToolError(res.detail, "flashlight_failed")
        val nowOn = SystemSettingsHub.isFlashlightOn(context)
        McpState.setCaption(res.detail)
        McpState.appendLog(res.detail)
        ActivityJournal.record(context, "flashlight", res.detail)
        return buildJsonObject {
            put("ok", true)
            put("flashlight_on", nowOn)
            put("detail", res.detail)
        }
    }

    private fun handleSetTimer(args: JsonObject): JsonObject {
        val seconds = args.optNullableInt("seconds") ?: args.optNullableInt("duration_seconds")
            ?: throw ToolError("Please pass 'seconds' for the timer duration.", "invalid_argument")
        val label = args.optString("label")
        val skipUi = args.optBoolean("skip_ui", true)
        val res = SystemSettingsHub.setTimer(context, seconds, label, skipUi)
        if (!res.ok) throw ToolError(res.detail, "timer_failed")
        McpState.setCaption(res.detail)
        McpState.appendLog(res.detail)
        ActivityJournal.record(context, "timer", res.detail)
        return buildJsonObject {
            put("ok", true)
            put("seconds", seconds)
            put("detail", res.detail)
        }
    }

    private fun handleSetAlarm(args: JsonObject): JsonObject {
        val hour = args.optNullableInt("hour")
            ?: throw ToolError("Please pass 'hour' (0..23) for the alarm.", "invalid_argument")
        val minute = args.optNullableInt("minute") ?: 0
        val label = args.optString("label")
        val skipUi = args.optBoolean("skip_ui", true)
        val res = SystemSettingsHub.setAlarm(context, hour, minute, label, skipUi)
        if (!res.ok) throw ToolError(res.detail, "alarm_failed")
        McpState.setCaption(res.detail)
        McpState.appendLog(res.detail)
        ActivityJournal.record(context, "alarm", res.detail)
        return buildJsonObject {
            put("ok", true)
            put("hour", hour)
            put("minute", minute)
            put("detail", res.detail)
        }
    }

    private fun handleSetVolume(args: JsonObject): JsonObject {
        val stream = args.optString("stream") ?: "media"
        val action = args.optString("action")
        // Accept BOTH 'level' and 'percent' so AntiGem listener & MCP schemas stay 100% aligned!
        val level = args.optNullableInt("level") ?: args.optNullableInt("percent")
        val res = SystemSettingsHub.setVolume(context, stream, action, level)
        if (!res.ok) throw ToolError(res.detail, "invalid_argument")
        McpState.setCaption(res.detail)
        McpState.appendLog(res.detail)
        return buildJsonObject {
            put("ok", true)
            put("stream", stream)
            if (res.valuePercent != null) put("percent", res.valuePercent)
            put("detail", res.detail)
        }
    }

    private fun handleSetBrightness(args: JsonObject): JsonObject {
        // Accept BOTH 'level' and 'percent'!
        val level = args.optNullableInt("level") ?: args.optNullableInt("percent")
        val auto = args["auto"]?.jsonPrimitive?.booleanOrNull
        val res = SystemSettingsHub.setBrightness(context, level, auto)
        if (!res.ok) throw ToolError(res.detail, "permission_required")
        McpState.setCaption(res.detail)
        return buildJsonObject {
            put("ok", true)
            if (res.valuePercent != null) put("percent", res.valuePercent)
            put("detail", res.detail)
        }
    }

    private fun handleSetScreenTimeout(args: JsonObject): JsonObject {
        val seconds = args.optInt("seconds", 60)
        val res = SystemSettingsHub.setScreenTimeout(context, seconds)
        if (!res.ok) throw ToolError(res.detail, "permission_required")
        return buildJsonObject { put("ok", true); put("detail", res.detail) }
    }

    private fun handleSetAutoRotate(args: JsonObject): JsonObject {
        val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
            ?: throw ToolError("Please pass enabled=true or enabled=false.", "invalid_argument")
        val res = SystemSettingsHub.setAutoRotate(context, enabled)
        if (!res.ok) throw ToolError(res.detail, "permission_required")
        return buildJsonObject { put("ok", true); put("enabled", enabled); put("detail", res.detail) }
    }

    private fun handleSetDnd(args: JsonObject): JsonObject {
        val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull
            ?: throw ToolError("Please pass enabled=true or enabled=false.", "invalid_argument")
        val res = SystemSettingsHub.setDnd(context, enabled)
        if (!res.ok) throw ToolError(res.detail, "permission_required")
        McpState.setCaption(res.detail)
        return buildJsonObject { put("ok", true); put("enabled", enabled); put("detail", res.detail) }
    }

    private fun handleOpenSystemPanel(args: JsonObject): JsonObject {
        val panel = args.reqString("panel")
        val res = SystemSettingsHub.openSystemPanel(context, panel)
        if (!res.ok) throw ToolError(res.detail, "invalid_argument")
        McpState.setCaption(res.detail)
        McpState.appendLog("Panel: $panel")
        return buildJsonObject { put("ok", true); put("panel", panel); put("detail", res.detail) }
    }

    private fun handleYouTubeSearch(args: JsonObject): JsonObject {
        requireActMode()
        val query = ai.skydive.agent.voice.SmartLocalBrain.cleanMediaQuery(args.reqString("query"))
            .ifBlank { args.reqString("query").trim() }
        val autoPlay = args.optBoolean("auto_play", true)
        ai.skydive.agent.core.PersonalMemory.recordMedia(context, query, "com.google.android.youtube")
        val encoded = java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8.name())
        val searchUri = android.net.Uri.parse("https://www.youtube.com/results?search_query=$encoded")
        val ytIntent = Intent(Intent.ACTION_VIEW, searchUri).apply {
            setPackage("com.google.android.youtube")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        SkydiveAccessibilityService.markExpectedTransition("com.google.android.youtube", 7000L)
        ai.skydive.agent.voice.LaunchAudioProtection.arm()
        val launched = runCatching { context.startActivity(ytIntent); true }.getOrDefault(false)
        if (!launched) {
            val webIntent = Intent(Intent.ACTION_VIEW, searchUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val webOk = runCatching { context.startActivity(webIntent); true }.getOrDefault(false)
            if (!webOk) throw ToolError("Couldn't open YouTube search for '$query'.", "youtube_launch_failed")
        }
        ActivityJournal.record(context, "youtube_search", "Searched YouTube: $query", "com.google.android.youtube")
        McpState.setHighlight(null)

        val initialTakeoverEpoch = SkydiveAccessibilityService.takeoverEpoch()
        var playedTitle = ""
        val svcForResults = SkydiveAccessibilityService.instance
        if (!autoPlay && svcForResults != null) {
            // Capture ranked visible results quickly so follow-up "Play the first result" / "Play the second one" works seamlessly!
            if (!sleepCheckingTakeover(220L, initialTakeoverEpoch)) {
                val snap = svcForResults.captureUiTree(maxNodes = 90)
                if (snap.foregroundPackage.contains("youtube", ignoreCase = true)) {
                    ai.skydive.agent.brain.JarvisContextMemory.extractRankedItemsFromNodes(
                        nodes = snap.nodes,
                        foregroundPkg = snap.foregroundPackage,
                        screenW = snap.screenWidth,
                        screenH = snap.screenHeight
                    )
                }
            }
        }
        if (autoPlay) {
            val svc = SkydiveAccessibilityService.instance
            if (svc != null) {
                val (screenW, screenH) = SkydiveAccessibilityService.screenSize(context)
                val qNorm = query.lowercase(Locale.US)
                val qTokens = qNorm.split(Regex("\\s+")).filter { it.length >= 2 }
                val skipExact = setOf(
                    "search", "navigate up", "home", "shorts", "subscriptions", "you", "library",
                    "notifications", "cast", "more options", "action menu", "subscribe", "filter",
                    "all", "videos", "unwatched", "watched", "recently uploaded", "live",
                    "clear", "voice search", "close", "dismiss", "cancel", "back", "filters",
                    "youtube", "explore", "trending", "music", "movies", "gaming", "news"
                )
                if (sleepCheckingTakeover(160L, initialTakeoverEpoch)) {
                    return buildJsonObject {
                        put("ok", false)
                        put("query", query)
                        put("auto_played", false)
                        put("error", "YouTube launch interrupted by user takeover.")
                        put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                    }
                }
                val deadlineMs = System.currentTimeMillis() + 5500L
                while (System.currentTimeMillis() < deadlineMs) {
                    if (McpState.mode.value == AgentMode.PAUSE || SkydiveAccessibilityService.takeoverEpoch() != initialTakeoverEpoch) {
                        break
                    }
                    val snap = svc.captureUiTree(maxNodes = 90)
                    if (!snap.foregroundPackage.contains("youtube", ignoreCase = true)) {
                        svc.waitForWindowChange(160L)
                        continue
                    }
                    ai.skydive.agent.brain.JarvisContextMemory.extractRankedItemsFromNodes(
                        nodes = snap.nodes,
                        foregroundPkg = snap.foregroundPackage,
                        screenW = snap.screenWidth,
                        screenH = snap.screenHeight
                    )

                    val candidates = snap.nodes.filter { n ->
                        val lbl = n.label.trim()
                        val low = lbl.lowercase(Locale.US)
                        val resId = n.viewIdResourceName.lowercase(Locale.US)
                        val w = n.rightPx - n.leftPx
                        val h = n.bottomPx - n.topPx
                        val inContentBand = n.topPx > screenH * 0.16 && n.bottomPx < screenH * 0.90
                        val bigEnough = w > screenW * 0.28 && h > 44
                        val isSearchBox = n.editable ||
                            resId.contains("search_edit_text") ||
                            resId.contains("search_bar") ||
                            resId.contains("toolbar") ||
                            (low == qNorm && h < screenH * 0.065)
                        val isChipOrChrome = low in skipExact ||
                            resId.contains("chip") ||
                            resId.contains("pivot_bar") ||
                            resId.contains("tab") ||
                            low.startsWith("search youtube") ||
                            low.startsWith("ad ") ||
                            low.contains("sponsored") ||
                            low.contains("install app") ||
                            low.contains("learn more") ||
                            low.contains("more options") ||
                            low.contains("action menu") ||
                            low.contains("open youtube")
                        inContentBand && bigEnough && !isSearchBox && !isChipOrChrome && lbl.length >= 4
                    }

                    // Rank best real video result: thumbnail/video resource ID > ALL tokens > duration/views > top card
                    val scored = candidates.sortedByDescending { n ->
                        val low = n.label.lowercase(Locale.US)
                        val resId = n.viewIdResourceName.lowercase(Locale.US)
                        val matchedTokens = qTokens.count { low.contains(it) }
                        var score = matchedTokens * 40
                        if (qTokens.isNotEmpty() && matchedTokens == qTokens.size) score += 80
                        if (resId.contains("thumbnail") || resId.contains("video_info") || resId.contains("result")) {
                            score += 45
                        }
                        if (low.contains("minute") || low.contains("second") || low.contains("hour") ||
                            low.contains("views") || low.contains("ago") || low.contains("play video") ||
                            low.contains("episode") || low.contains("full")
                        ) {
                            score += 35
                        }
                        if (n.clickable) score += 20
                        // Prefer upper results (first video) on tie
                        score -= (n.topPx * 10 / maxOf(1, screenH))
                        if (low.contains("shorts") && !qNorm.contains("short")) score -= 30
                        score
                    }
                    val best = scored.firstOrNull { n ->
                        val low = n.label.lowercase(Locale.US)
                        qTokens.isEmpty() || qTokens.any { low.contains(it) } ||
                            low.contains("minute") || low.contains("views") || low.contains("episode")
                    }

                    if (best != null) {
                        val tapRes = svc.tapNodeOrPoint(best.id, best.centerX, best.centerY, null)
                        McpState.setHighlight(null)
                        if (tapRes.ok) {
                            playedTitle = best.label.take(90)
                            ActivityJournal.record(context, "youtube_play", "Playing: $playedTitle", "com.google.android.youtube")
                            break
                        }
                    }
                    svc.waitForWindowChange(180L)
                }
            }
        }

        val detail = when {
            playedTitle.isNotEmpty() -> "Playing \"$playedTitle\" on YouTube."
            autoPlay && SkydiveAccessibilityService.instance == null ->
                "Opened YouTube search for \"$query\" — turn on Screen Control in Permissions so I can auto-tap play."
            autoPlay -> "Opened YouTube search for \"$query\" — tap a video to start."
            else -> "Opened YouTube search for \"$query\"."
        }
        McpState.setCaption(detail)
        McpState.appendLog("YouTube: $detail")
        return buildJsonObject {
            put("ok", true)
            put("query", query)
            put("auto_played", playedTitle.isNotEmpty())
            if (playedTitle.isNotEmpty()) put("video_title", playedTitle)
            put("detail", detail)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleSkipAd(): JsonObject {
        val svc = requireAccessibility()
        val res = svc.trySkipVisibleAd(forceManual = true)
        if (!res.ok) {
            return buildJsonObject {
                put("ok", false)
                put("skipped", false)
                put("detail", res.detail)
                put("epoch_id", res.epochId)
            }
        }
        McpState.setCaption(res.detail)
        McpState.appendLog(res.detail)
        ActivityJournal.record(context, "skip_ad", res.detail)
        return buildJsonObject {
            put("ok", true)
            put("skipped", true)
            put("ads_skipped_count", SkydiveAccessibilityService.adsSkippedCount.get())
            put("detail", res.detail)
            put("epoch_id", res.epochId)
        }
    }

    private fun handleSetAutoSkipAds(args: JsonObject): JsonObject {
        val enabled = args.optBoolean("enabled", true)
        if (!AutomationSettings.setEnabled(context, AutomationFeature.AUTO_SKIP_ADS, enabled)) {
            return buildJsonObject {
                put("ok", false)
                put("status", "play_safe_mode")
                put("auto_skip_ads", false)
                put("detail", "Automatic ad skipping is excluded from Play-Safe mode (available in Sideload Automation edition).")
            }
        }
        SkydiveAccessibilityService.autoSkipAdsEnabled = enabled
        McpState.bumpAutomationRevision()
        val msg = if (enabled) "Auto-skip ads turned on." else "Auto-skip ads turned off."
        McpState.setCaption(msg)
        McpState.appendLog(msg)
        return buildJsonObject {
            put("ok", true)
            put("auto_skip_ads", enabled)
            put("detail", msg)
        }
    }

    private fun handleAutomationStatus(): JsonObject = buildJsonObject {
        put("ok", true)
        put("settings", AutomationSettings.toJsonSummary(context))
        put("auto_scroll_running", McpState.autoScrollRunning.value)
        put("reels_autoscroll_running", McpState.reelsAutoScrollRunning.value)
        put("accessibility_connected", SkydiveAccessibilityService.instance != null)
        put("notification_listener_enabled", AutomationSettings.isBuildSupported() && SkydiveNotificationService.isEnabled(context))
        put("overlay_permitted", AutomationSettings.isBuildSupported() && Settings.canDrawOverlays(context))
        put("ads_skipped_count", SkydiveAccessibilityService.adsSkippedCount.get())
    }

    private fun handleSetAutomationFeature(args: JsonObject): JsonObject {
        val rawKey = args.reqString("feature")
        val enabled = args.optBoolean("enabled", true)
        val feature = AutomationFeature.fromKey(rawKey)
            ?: throw ToolError("Unknown automation feature '$rawKey'.", "invalid_argument")
        if (!AutomationSettings.setEnabled(context, feature, enabled)) {
            return buildJsonObject {
                put("ok", false)
                put("status", "play_safe_mode")
                put("feature", feature.key)
                put("enabled", false)
                put("fallback", feature.playSafeFallback)
                put("detail", "${feature.label} is unavailable in Play-Safe mode. ${feature.playSafeFallback}")
            }
        }
        if (feature == AutomationFeature.AUTO_SKIP_ADS) {
            SkydiveAccessibilityService.autoSkipAdsEnabled = enabled
        } else if (feature == AutomationFeature.FLOATING_OVERLAY_HUD) {
            if (!enabled) {
                runCatching { ai.skydive.agent.overlay.OverlayService.stop(context) }
            } else if (Settings.canDrawOverlays(context)) {
                runCatching { ai.skydive.agent.overlay.OverlayService.start(context) }
            }
        } else if (feature == AutomationFeature.AUTO_SCROLL && !enabled) {
            SkydiveAccessibilityService.instance?.toggleAutoScroll(enable = false)
        } else if (feature == AutomationFeature.REELS_AUTOMATION && !enabled) {
            SkydiveAccessibilityService.instance?.toggleReelsAutoScroll(enable = false)
        }
        McpState.bumpAutomationRevision()
        return buildJsonObject {
            put("ok", true)
            put("feature", feature.key)
            put("enabled", enabled)
            put("detail", "${feature.label} turned ${if (enabled) "on" else "off"}.")
        }
    }

    private fun handleAutoScroll(args: JsonObject): JsonObject {
        val enable = args.optBoolean("enable", true)
        val direction = args.optString("direction") ?: AutomationSettings.getAutoScrollDirection(context)
        val intervalMs = args.optLong("interval_ms") ?: AutomationSettings.getAutoScrollIntervalMs(context)
        if (!enable) {
            SkydiveAccessibilityService.instance?.toggleAutoScroll(enable = false)
            McpState.setAutoScrollRunning(false)
            return buildJsonObject { put("ok", true); put("running", false); put("detail", "Auto-scroll stopped.") }
        }
        if (!AutomationSettings.isEnabled(context, AutomationFeature.AUTO_SCROLL)) {
            return buildJsonObject {
                put("ok", false)
                put("status", if (AutomationSettings.isBuildSupported()) "disabled_by_user" else "play_safe_mode")
                put("detail", if (AutomationSettings.isBuildSupported()) {
                    "Enable Automatic Scrolling in Automation Studio."
                } else {
                    "Automatic Scrolling is excluded from Play-Safe mode."
                })
            }
        }
        val svc = requireAccessibility(AutomationFeature.AUTO_SCROLL)
        return svc.toggleAutoScroll(enable = true, direction = direction, intervalMs = intervalMs)
    }

    private fun handleReelsAutoScroll(args: JsonObject): JsonObject {
        val action = args.optString("action")?.lowercase()
        val appName = args.optString("app_name") ?: "instagram"
        if (action == "next" || action == "prev") {
            val svc = requireAccessibility(AutomationFeature.REELS_AUTOMATION)
            val outcome = svc.stepReel(action)
            return buildJsonObject {
                put("ok", outcome.ok)
                put("action", action)
                put("detail", outcome.detail)
                put("epoch_id", outcome.epochId)
            }
        }
        val enable = if (action == "stop") false else args.optBoolean("enable", true)
        if (!enable) {
            SkydiveAccessibilityService.instance?.toggleReelsAutoScroll(enable = false, appName = appName)
            McpState.setReelsAutoScrollRunning(false)
            return buildJsonObject { put("ok", true); put("running", false); put("detail", "Reels Pilot stopped.") }
        }
        if (!AutomationSettings.isEnabled(context, AutomationFeature.REELS_AUTOMATION)) {
            val pkg = when {
                appName.contains("lite", true) -> "com.instagram.lite"
                appName.contains("tiktok", true) -> "com.zhiliaoapp.musically"
                appName.contains("youtube", true) -> "com.google.android.youtube"
                appName.contains("facebook", true) -> "com.facebook.katana"
                else -> "com.instagram.android"
            }
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launch != null) runCatching { context.startActivity(launch) }
            return buildJsonObject {
                put("ok", launch != null)
                put("running", false)
                put("status", if (AutomationSettings.isBuildSupported()) "disabled_by_user" else "play_safe_mode")
                put("detail", "Opened $appName manually — auto-advance requires Reels Pilot in Sideload Automation edition.")
            }
        }
        val svc = requireAccessibility(AutomationFeature.REELS_AUTOMATION)
        val autoLoop = args.optBoolean("auto_loop", AutomationSettings.isReelsAutoLoop(context))
        return svc.toggleReelsAutoScroll(enable = true, appName = appName, autoLoop = autoLoop)
    }

    private fun handleSocialInboxSweep(args: JsonObject): JsonObject {
        val raw = args.optString("apps").orEmpty()
        val apps = if (raw.isBlank()) listOf("whatsapp", "instagram", "messenger", "tiktok", "gmail")
        else raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val svc = SkydiveAccessibilityService.instance
        return if (svc != null && AutomationSettings.isEnabled(context, AutomationFeature.MESSENGER_AUTOMATION)) {
            svc.sweepSocialAndEmailInboxes(apps)
        } else {
            buildJsonObject {
                put("ok", AutomationSettings.isEnabled(context, AutomationFeature.NOTIFICATION_REPLIES))
                put("status", if (AutomationSettings.isBuildSupported()) "notifications_only" else "play_safe_mode")
                put("live_notifications", SkydiveNotificationService.getSocialInboxSnapshot())
                put("detail", if (AutomationSettings.isBuildSupported()) {
                    "Returned active social notifications (enable Screen Control & Messenger Automation for full inbox sweep)."
                } else {
                    "Full inbox sweep is excluded from Play-Safe mode."
                })
            }
        }
    }

    private fun handleReplyNotification(args: JsonObject): JsonObject {
        val app = args.optString("app").orEmpty()
        val sender = args.reqString("sender")
        val reply = args.reqString("reply_text")
        val confirmed = isConfirmed(args)
        if (!AutomationSettings.isEnabled(context, AutomationFeature.NOTIFICATION_REPLIES)) {
            return buildJsonObject {
                put("ok", false)
                put("status", if (AutomationSettings.isBuildSupported()) "disabled_by_user" else "play_safe_mode")
                put("detail", "Notification Reading & Replies is unavailable in this mode.")
            }
        }
        if (!confirmed) {
            McpState.requestConfirmation(
                PendingConfirmation(
                    title = "Reply to $sender?",
                    detail = "\"$reply\"",
                    confirmLabel = "Send Reply",
                    isDestructive = false,
                    toolName = "reply_notification",
                    confirmedArgs = buildJsonObject {
                        put("app", app)
                        put("sender", sender)
                        put("reply_text", reply)
                        put("confirmed", true)
                    },
                    spokenPrompt = "Reply \"$reply\" to $sender?"
                )
            )
            return buildJsonObject {
                put("ok", true)
                put("needs_confirmation", true)
                put("detail", "Waiting for your tap on Send Reply.")
            }
        }
        val res = SkydiveNotificationService.replyToNotification(app, sender, reply)
        return buildJsonObject {
            put("ok", res.ok)
            put("app", res.appLabel)
            put("sender", res.sender)
            put("detail", res.detail)
        }
    }

    private fun handleMessengerMessage(args: JsonObject): JsonObject {
        val appName = args.reqString("app_name")
        val recipient = args.reqString("recipient")
        val message = args.reqString("message")
        val confirmed = isConfirmed(args)
        val order = ai.skydive.agent.automation.SmartTaskPilot.buildMessageOrder(appName, recipient, message)
        if (order != null && AutomationSettings.isEnabled(context, AutomationFeature.MESSENGER_AUTOMATION) && SkydiveAccessibilityService.instance != null) {
            val res = ai.skydive.agent.automation.SmartTaskPilot.executeMessageOrder(context, order, autoSend = confirmed)
            return buildJsonObject {
                put("ok", res.ok)
                put("needs_confirmation", res.needsConfirmation)
                put("method", res.method)
                put("detail", res.detail)
            }
        }
        val draft = ContactsAndCommsHub.openSocialMessageDraft(context, appName, recipient, message)
        return buildJsonObject {
            put("ok", draft.ok)
            put("needs_confirmation", false)
            put("sent", false)
            put("method", "play_safe_draft")
            put("detail", draft.detail)
        }
    }

    private fun handleCaptureScreen(args: JsonObject): JsonObject {
        val svc = requireAccessibility()
        val includeB64 = args.optBoolean("include_base64", false)
        val shot = svc.captureScreenJpeg(maxWidth = 1080, quality = 84)
            ?: throw ToolError("Couldn't capture a screenshot (requires Android 11+ and Screen Control).", "screenshot_failed")
        val (file, dims) = shot
        val summary = svc.quickScreenSummary()
        return buildJsonObject {
            put("ok", true)
            put("path", file.absolutePath)
            put("width", dims.first)
            put("height", dims.second)
            put("size_bytes", file.length())
            put("foreground_package", SkydiveAccessibilityService.foregroundPackage())
            put("summary", summary)
            if (includeB64 && file.length() <= 900_000L) {
                val b64 = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                put("image_jpeg_base64", b64)
            }
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleExtractScreenText(args: JsonObject): JsonObject {
        requireAccessibility()
        val script = args.optString("script") ?: "auto"
        val copyToClip = args.optBoolean("copy_to_clipboard", false)
        McpState.setCaption("Scanning screen text offline…")
        val res = ImageToolsHub.extractScreenText(context, script = script)
        if (copyToClip && res.text.isNotEmpty()) {
            copyTextToClipboardSync("Skydive OCR", res.text)
        }
        val summaryMsg = if (res.text.isEmpty()) {
            "No readable text detected on screen."
        } else if (copyToClip) {
            "Extracted & copied ${res.text.length} characters from screen."
        } else {
            res.detail
        }
        McpState.setCaption(summaryMsg)
        McpState.appendLog("Screen OCR: $summaryMsg (${res.durationMs}ms)")
        return buildJsonObject {
            put("ok", res.ok)
            if (!res.ok) put("error", res.detail)
            put("text", res.text)
            put("block_count", res.blocks.size)
            put("copied_to_clipboard", copyToClip && res.text.isNotEmpty())
            put("duration_ms", res.durationMs)
            put("detail", summaryMsg)
            put(
                "blocks",
                buildJsonArray {
                    for (b in res.blocks.take(50)) {
                        add(
                            buildJsonObject {
                                put("text", b.text)
                                put(
                                    "bounds_px",
                                    buildJsonArray {
                                        add(JsonPrimitive(b.leftPx))
                                        add(JsonPrimitive(b.topPx))
                                        add(JsonPrimitive(b.rightPx))
                                        add(JsonPrimitive(b.bottomPx))
                                    }
                                )
                            }
                        )
                    }
                }
            )
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleOcrImage(args: JsonObject): JsonObject {
        val input = args.reqString("input_path_or_uri")
        val script = args.optString("script") ?: "auto"
        val copyToClip = args.optBoolean("copy_to_clipboard", false)
        McpState.setCaption("Reading text from image…")
        val res = ImageToolsHub.extractText(context, input, script = script)
        if (copyToClip && res.text.isNotEmpty()) {
            copyTextToClipboardSync("Skydive OCR", res.text)
        }
        McpState.setCaption(res.detail)
        McpState.appendLog("Image OCR: ${res.detail} (${res.durationMs}ms)")
        return buildJsonObject {
            put("ok", res.ok)
            if (!res.ok) put("error", res.detail)
            put("text", res.text)
            put("block_count", res.blocks.size)
            put("copied_to_clipboard", copyToClip && res.text.isNotEmpty())
            put("duration_ms", res.durationMs)
            put("detail", res.detail)
        }
    }

    private fun handleListMacros(): JsonObject {
        val macros = MacroHub.listMacros(context)
        return buildJsonObject {
            put("ok", true)
            put("count", macros.size)
            put(
                "macros",
                buildJsonArray {
                    for (m in macros) {
                        add(
                            buildJsonObject {
                                put("id", m.id)
                                put("name", m.name)
                                put("description", m.description)
                                put("built_in", m.builtIn)
                                put("step_count", m.steps.size)
                                put("triggers", buildJsonArray { m.triggers.forEach { add(JsonPrimitive(it)) } })
                                put(
                                    "steps",
                                    buildJsonArray {
                                        for (s in m.steps) {
                                            add(
                                                buildJsonObject {
                                                    put("tool", s.tool)
                                                    put("args", s.args)
                                                    if (s.label.isNotEmpty()) put("label", s.label)
                                                }
                                            )
                                        }
                                    }
                                )
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleRunMacro(args: JsonObject): JsonObject {
        requireActMode()
        val query = args.reqString("name_or_id")
        val res = MacroHub.runMacro(context, this, query)
        if (!res.ok) throw ToolError(res.detail, "macro_failed")
        return buildJsonObject {
            put("ok", true)
            put("macro", res.macroName)
            put("completed_steps", res.completedSteps)
            put("total_steps", res.totalSteps)
            put("duration_ms", res.durationMs)
            put("detail", res.detail)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleSaveMacro(args: JsonObject): JsonObject {
        val name = args.reqString("name")
        val desc = args.optString("description").orEmpty()
        val triggers = (args["triggers"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()
        val stepsArr = args["steps"] as? JsonArray
            ?: throw ToolError("Please include a 'steps' array to save a macro.", "invalid_argument")
        val parsedSteps = stepsArr.mapIndexed { idx, el ->
            val obj = el as? JsonObject
                ?: throw ToolError("Step ${idx + 1} must be an object.", "invalid_argument")
            val tName = obj.reqString("tool")
            val tArgs = obj["args"] as? JsonObject ?: JsonObject(emptyMap())
            val lbl = obj.optString("label").orEmpty()
            MacroStep(tool = tName, args = tArgs, label = lbl)
        }
        val saved = MacroHub.saveMacro(context, name, desc, triggers, parsedSteps)
        McpState.appendLog("Saved macro: ${saved.name} (${saved.steps.size} steps)")
        return buildJsonObject {
            put("ok", true)
            put("id", saved.id)
            put("name", saved.name)
            put("step_count", saved.steps.size)
            put("detail", "Saved macro '${saved.name}' with ${saved.steps.size} steps.")
        }
    }

    private fun handleDeleteMacro(args: JsonObject): JsonObject {
        val target = args.reqString("name_or_id")
        val deleted = MacroHub.deleteMacro(context, target)
        if (!deleted) {
            throw ToolError("Couldn't find a custom macro named '$target' (built-in macros stay available).", "not_found")
        }
        McpState.appendLog("Deleted custom macro: $target")
        return buildJsonObject {
            put("ok", true)
            put("deleted", target)
            put("detail", "Deleted custom macro '$target'.")
        }
    }

    private fun handlePlayMusic(args: JsonObject): JsonObject {
        val query = args.reqString("query")
        val pkg = args.optString("app_package")
        val res = SystemSettingsHub.playMusic(context, query, pkg)
        if (res.needsYouTubeSearchFallback && query.isNotBlank()) {
            return handleYouTubeSearch(
                buildJsonObject {
                    put("query", query)
                    put("auto_play", true)
                }
            )
        }
        if (!res.ok) throw ToolError(res.detail, "music_failed")
        McpState.setCaption(res.detail)
        McpState.appendLog(res.detail)
        return buildJsonObject { put("ok", true); put("detail", res.detail) }
    }

    private fun handleMediaControl(args: JsonObject): JsonObject {
        val action = args.reqString("action")
        val res = SystemSettingsHub.mediaControl(context, action)
        if (!res.ok) throw ToolError(res.detail, "media_control_failed")
        McpState.setCaption(res.detail)
        return buildJsonObject { put("ok", true); put("action", action); put("detail", res.detail) }
    }

    private fun handleGetClipboard(): JsonObject {
        val text = runOnMainThreadSync {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        }.orEmpty()
        return buildJsonObject {
            put("ok", true)
            put("text", text)
            put("length", text.length)
            if (text.isEmpty() && !McpState.appInForeground.value) {
                put("note", "Clipboard is empty or restricted by Android 10+ while Skydive is in the background.")
            }
        }
    }

    private fun copyTextToClipboardSync(label: String, text: String): Boolean =
        runOnMainThreadSync {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text))
                true
            } else {
                false
            }
        } ?: false

    private fun handleSetClipboard(args: JsonObject): JsonObject {
        val text = args.reqString("text")
        val label = args.optString("label") ?: "Skydive"
        val copied = copyTextToClipboardSync(label, text)
        if (!copied) throw ToolError("Clipboard isn't available right now.", "clipboard_failed")
        McpState.appendLog("Copied ${text.length} chars to clipboard")
        return buildJsonObject {
            put("ok", true)
            put("length", text.length)
            put("detail", "Copied to your clipboard.")
        }
    }

    private fun handleListFiles(args: JsonObject): JsonObject {
        val path = args.optString("path")
        val limit = args.optInt("limit", 50)
        val entries = MediaAndFileHub.listFiles(context, path, limit)
        return buildJsonObject {
            put("ok", true)
            put("count", entries.size)
            put("all_files_permitted", MediaAndFileHub.hasAllFilesAccess())
            put(
                "files",
                buildJsonArray {
                    for (e in entries) {
                        add(
                            buildJsonObject {
                                put("name", e.name)
                                put("path", e.path)
                                put("is_directory", e.isDirectory)
                                put("size_bytes", e.sizeBytes)
                                put("last_modified_ms", e.lastModifiedMs)
                                put("mime_type", e.mimeType)
                                if (e.contentUri != null) put("content_uri", e.contentUri)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleSearchFiles(args: JsonObject): JsonObject {
        val query = args.reqString("query")
        val extList = buildList {
            args.optString("extension")?.let { add(it) }
            (args["extensions"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.let { addAll(it) }
        }
        val limit = args.optInt("limit", 30)
        val entries = MediaAndFileHub.searchFiles(context, query, extList, limit)
        return buildJsonObject {
            put("ok", true)
            put("count", entries.size)
            put(
                "files",
                buildJsonArray {
                    for (e in entries) {
                        add(
                            buildJsonObject {
                                put("name", e.name)
                                put("path", e.path)
                                put("size_bytes", e.sizeBytes)
                                put("last_modified_ms", e.lastModifiedMs)
                                put("mime_type", e.mimeType)
                                if (e.contentUri != null) put("content_uri", e.contentUri)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleGetFileInfo(args: JsonObject): JsonObject {
        val target = args.optString("path_or_uri") ?: args.optString("path")
            ?: throw ToolError("Please tell me which file path or URI to inspect.", "invalid_argument")
        val info = MediaAndFileHub.getFileInfo(context, target)
        return buildJsonObject {
            put("ok", true)
            put("name", info.name)
            put("path", info.path)
            put("is_directory", info.isDirectory)
            put("size_bytes", info.sizeBytes)
            put("last_modified_ms", info.lastModifiedMs)
            put("mime_type", info.mimeType)
            if (info.contentUri != null) put("content_uri", info.contentUri)
        }
    }

    private fun handleReadTextFile(args: JsonObject): JsonObject {
        val path = args.reqString("path")
        val maxBytes = args.optInt("max_bytes", 65_536)
        val slice = MediaAndFileHub.readTextFile(context, path, maxBytes)
        return buildJsonObject {
            put("ok", true)
            put("path", slice.path)
            put("size_bytes", slice.sizeBytes)
            put("bytes_read", slice.bytesRead)
            put("truncated", slice.truncated)
            put("content", slice.content)
        }
    }

    private fun handleListMediaFiles(args: JsonObject): JsonObject {
        val kind = args.optString("kind") ?: "video"
        val limit = args.optInt("limit", 25)
        val items = MediaAndFileHub.listMediaFiles(context, kind, limit)
        return buildJsonObject {
            put("ok", true)
            put("kind", kind)
            put("count", items.size)
            put(
                "items",
                buildJsonArray {
                    for (m in items) {
                        add(
                            buildJsonObject {
                                put("name", m.name)
                                put("path", m.path)
                                put("content_uri", m.contentUri)
                                put("size_bytes", m.sizeBytes)
                                put("duration_ms", m.durationMs)
                                put("mime_type", m.mimeType)
                                put("date_modified", m.dateModifiedSec)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleCreateFolder(args: JsonObject): JsonObject {
        val path = args.reqString("path")
        val res = try {
            FileOpsHub.createFolder(context, path)
        } catch (e: java.io.IOException) {
            throw ToolError(e.message ?: "Couldn't create folder here due to Android scoped storage.", "storage_permission_required")
        }
        return buildJsonObject { put("ok", res.ok); put("path", res.path); put("detail", res.detail) }
    }

    private fun handleCopyFile(args: JsonObject): JsonObject {
        val src = args.reqString("source")
        val dst = args.reqString("destination")
        val overwrite = args.optBoolean("overwrite", false)
        val confirmed = isConfirmed(args)
        val res = FileOpsHub.copyFile(context, src, dst, overwrite, confirmed)
        return buildJsonObject { put("ok", res.ok); put("path", res.path); put("detail", res.detail) }
    }

    private fun handleMoveFile(args: JsonObject): JsonObject {
        val src = args.reqString("source")
        val dst = args.reqString("destination")
        val overwrite = args.optBoolean("overwrite", false)
        val confirmed = isConfirmed(args)
        val res = FileOpsHub.moveFile(context, src, dst, overwrite, confirmed)
        return buildJsonObject { put("ok", res.ok); put("path", res.path); put("detail", res.detail) }
    }

    private fun handleRenameFile(args: JsonObject): JsonObject {
        val path = args.reqString("path")
        val newName = args.reqString("new_name")
        val overwrite = args.optBoolean("overwrite", false)
        val confirmed = isConfirmed(args)
        val res = FileOpsHub.renameFile(context, path, newName, overwrite, confirmed)
        return buildJsonObject { put("ok", res.ok); put("path", res.path); put("detail", res.detail) }
    }

    private fun handleDeleteFile(args: JsonObject): JsonObject {
        val path = args.reqString("path")
        val permanent = args.optBoolean("permanent", false)
        val confirmed = isConfirmed(args)
        val target = MediaAndFileHub.resolveConfinedFile(context, path)
        if (!target.exists()) {
            throw ToolError("Couldn't find '${target.name}'.", "not_found")
        }

        if (!confirmed) {
            val actionLabel = if (permanent) "Permanently delete ${target.name}?" else "Move ${target.name} to Trash?"
            McpState.requestConfirmation(
                PendingConfirmation(
                    title = actionLabel,
                    detail = if (permanent) "This cannot be undone." else "You can restore it anytime from Skydive Trash.",
                    confirmLabel = if (permanent) "Delete Forever" else "Move to Trash",
                    isDestructive = true,
                    toolName = "delete_file",
                    confirmedArgs = buildJsonObject {
                        put("path", target.path)
                        put("permanent", permanent)
                        put("confirmed", true)
                    },
                    spokenPrompt = actionLabel
                )
            )
            return buildJsonObject {
                put("ok", true)
                put("needs_confirmation", true)
                put("path", target.path)
                put("permanent", permanent)
                put("prompt", actionLabel)
                put("detail", "Please confirm before deleting '${target.name}'.")
            }
        }

        val res = FileOpsHub.deleteFile(context, target.path, permanent, confirmed = true)
        McpState.setCaption(res.detail)
        McpState.appendLog(res.detail)
        return buildJsonObject {
            put("ok", res.ok)
            put("path", res.path)
            if (res.trashName != null) put("trash_name", res.trashName)
            put("permanent", permanent)
            put("detail", res.detail)
        }
    }

    private fun handleListTrash(): JsonObject {
        val items = FileOpsHub.listTrash(context)
        return buildJsonObject {
            put("ok", true)
            put("count", items.size)
            put(
                "items",
                buildJsonArray {
                    for (it in items) {
                        add(
                            buildJsonObject {
                                put("trash_name", it.trashName)
                                put("original_path", it.originalPath)
                                put("size_bytes", it.sizeBytes)
                                put("trashed_at_ms", it.trashedAtMs)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun handleRestoreTrashedFile(args: JsonObject): JsonObject {
        val trashName = args.reqString("trash_name")
        val res = FileOpsHub.restoreTrashedFile(context, trashName)
        McpState.setCaption(res.detail)
        return buildJsonObject { put("ok", res.ok); put("path", res.path); put("detail", res.detail) }
    }

    private fun handleShareMediaToApp(args: JsonObject): JsonObject {
        requireActMode()
        enforceSafetyGate("share_media_to_app", args, "")
        val contentUri = args.reqString("content_uri").trim()
        if (!contentUri.startsWith("content://")) {
            throw ToolError("Please pass a valid media content:// URI from list_media_files.", "invalid_uri")
        }
        val parsedUri = runCatching { android.net.Uri.parse(contentUri) }.getOrNull()
            ?: throw ToolError("Invalid content URI.", "invalid_uri")
        val uriReachable = runCatching {
            context.contentResolver.openAssetFileDescriptor(parsedUri, "r")?.use { true } ?: false
        }.getOrDefault(false)
        if (!uriReachable) {
            throw ToolError("Couldn't open that media URI ('$contentUri'). Pick a valid item from list_media_files.", "uri_not_found")
        }
        val mimeType = args.optString("mime_type") ?: (context.contentResolver.getType(parsedUri) ?: "*/*")
        val targetPackage = args.optString("target_package")
        val title = args.optString("title")
        val text = args.optString("text")

        if (!isConfirmed(args)) {
            val destLabel = targetPackage ?: "share sheet"
            McpState.requestConfirmation(
                PendingConfirmation(
                    title = "Share media to $destLabel?",
                    detail = title?.takeIf { it.isNotBlank() } ?: contentUri.substringAfterLast('/'),
                    confirmLabel = "Share",
                    isDestructive = false,
                    toolName = "share_media_to_app",
                    confirmedArgs = buildJsonObject {
                        put("content_uri", contentUri)
                        put("mime_type", mimeType)
                        if (targetPackage != null) put("target_package", targetPackage)
                        if (title != null) put("title", title)
                        if (text != null) put("text", text)
                        put("confirmed", true)
                    },
                    spokenPrompt = "Share this media to $destLabel?"
                )
            )
            return buildJsonObject {
                put("ok", true)
                put("needs_confirmation", true)
                put("content_uri", contentUri)
                put("target_package", targetPackage ?: "chooser")
                put("detail", "Confirm before sharing to $destLabel.")
                put("epoch_id", SkydiveAccessibilityService.currentEpoch())
            }
        }

        SkydiveAccessibilityService.markExpectedTransition(targetPackage, 3000L)
        runCatching {
            MediaAndFileHub.shareMediaToApp(
                context = context,
                contentUri = contentUri,
                mimeType = mimeType,
                targetPackage = targetPackage,
                title = title,
                text = text
            )
        }.onFailure {
            throw ToolError("Couldn't share that file to ${targetPackage ?: "the app"} right now.", "share_failed")
        }

        McpState.setCaption("Sharing to ${targetPackage ?: "app"}…")
        McpState.appendLog("Shared media -> ${targetPackage ?: "chooser"}")
        return buildJsonObject {
            put("ok", true)
            put("content_uri", contentUri)
            put("target_package", targetPackage ?: "chooser")
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleRemoveBackground(args: JsonObject): JsonObject {
        val input = args.reqString("input_path_or_uri")
        val output = args.optString("output_path")
        McpState.setCaption("Removing background locally…")
        val res = ImageToolsHub.removeBackground(context, input, output)
        McpState.setCaption(res.detail)
        McpState.appendLog("Removed background (${res.durationMs}ms)")
        return buildJsonObject {
            put("ok", res.ok)
            put("output_path", res.outputPath)
            if (res.contentUri != null) put("content_uri", res.contentUri)
            put("width", res.width)
            put("height", res.height)
            put("duration_ms", res.durationMs)
            put("detail", res.detail)
        }
    }

    private fun handleHighlightOverlay(args: JsonObject): JsonObject {
        val nodeId = args.optString("node_id")
        val label = args.optString("label") ?: "Look here"
        val snap = nodeId?.let { SkydiveAccessibilityService.instance?.resolveCachedNode(it) }

        val highlight = if (snap != null) {
            OverlayHighlight(
                leftPx = snap.leftPx.toFloat(),
                topPx = snap.topPx.toFloat(),
                rightPx = snap.rightPx.toFloat(),
                bottomPx = snap.bottomPx.toFloat(),
                label = label
            )
        } else {
            var lRaw = args["left"]?.jsonPrimitive?.doubleOrNull
            var tRaw = args["top"]?.jsonPrimitive?.doubleOrNull
            var rRaw = args["right"]?.jsonPrimitive?.doubleOrNull
            var bRaw = args["bottom"]?.jsonPrimitive?.doubleOrNull
            if (lRaw == null || tRaw == null || rRaw == null || bRaw == null) {
                val xRaw = args["x"]?.jsonPrimitive?.doubleOrNull
                val yRaw = args["y"]?.jsonPrimitive?.doubleOrNull
                val wRaw = args["width"]?.jsonPrimitive?.doubleOrNull
                val hRaw = args["height"]?.jsonPrimitive?.doubleOrNull
                if (xRaw != null && yRaw != null && wRaw != null && hRaw != null) {
                    lRaw = xRaw
                    tRaw = yRaw
                    rRaw = xRaw + wRaw
                    bRaw = yRaw + hRaw
                }
            }
            if (lRaw == null || tRaw == null || rRaw == null || bRaw == null ||
                !lRaw.isFinite() || !tRaw.isFinite() || !rRaw.isFinite() || !bRaw.isFinite()
            ) {
                return buildJsonObject {
                    put("ok", true)
                    put("ignored", true)
                    put("reason", "Ignored non-finite highlight coordinates safely.")
                    put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                }
            }
            val (l, t) = clampCoords(lRaw.toFloat(), tRaw.toFloat())
            val (r, b) = clampCoords(rRaw.toFloat(), bRaw.toFloat())
            if (r <= l || b <= t) {
                return buildJsonObject {
                    put("ok", true)
                    put("ignored", true)
                    put("reason", "Ignored empty highlight rectangle safely.")
                    put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                }
            }
            OverlayHighlight(leftPx = l, topPx = t, rightPx = r, bottomPx = b, label = label)
        }

        McpState.setHighlight(highlight)
        return buildJsonObject {
            put("ok", true)
            put("ignored", false)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleSelectScreenItem(args: JsonObject): JsonObject {
        if (McpState.mode.value == AgentMode.PAUSE) {
            throw ToolError("Screen control is paused. Resume to continue.", "paused")
        }
        val index = (args.optNullableInt("index") ?: 1).coerceIn(1, 10)
        val svc = requireAccessibility()
        val tree = svc.captureUiTree(maxNodes = 100)
        val ranked = ai.skydive.agent.brain.JarvisContextMemory.extractRankedItemsFromNodes(
            nodes = tree.nodes,
            foregroundPkg = tree.foregroundPackage,
            screenW = tree.screenWidth,
            screenH = tree.screenHeight
        ).ifEmpty {
            ai.skydive.agent.brain.JarvisContextMemory.getVisibleScreenItems()
        }
        if (ranked.isEmpty()) {
            throw ToolError("No selectable results or cards are visible on screen right now.", "no_visible_items")
        }
        val chosen = ranked.getOrNull(index - 1)
            ?: throw ToolError("Only ${ranked.size} visible items found on screen (asked for #$index).", "index_out_of_range")

        enforceSafetyGate("select_screen_item", args, chosen.title)

        if (McpState.mode.value == AgentMode.GUIDE) {
            McpState.setHighlight(
                OverlayHighlight(
                    leftPx = chosen.centerX - 60f,
                    topPx = chosen.centerY - 36f,
                    rightPx = chosen.centerX + 60f,
                    bottomPx = chosen.centerY + 36f,
                    label = "#$index: ${chosen.title.take(36)}",
                    pointerX = chosen.centerX,
                    pointerY = chosen.centerY,
                    kind = "spotlight",
                    autoExpireMs = 4000L
                )
            )
            return buildJsonObject {
                put("ok", true)
                put("mode", "guide")
                put("executed", false)
                put("index", index)
                put("title", chosen.title)
                put("detail", "Highlighted item #$index: \"${chosen.title}\".")
                put("epoch_id", tree.epochId)
            }
        }

        val outcome = svc.tapNodeOrPoint(chosen.nodeId, chosen.centerX, chosen.centerY, null)
        if (!outcome.ok) {
            throw ToolError("Found item #$index (\"${chosen.title}\"), but couldn't tap it.", "select_item_failed")
        }
        val cleanTitle = chosen.title.take(72)
        val detail = "Opening #$index: \"$cleanTitle\"."
        McpState.setCaption(detail)
        McpState.appendLog("Selected item #$index: $cleanTitle")
        return buildJsonObject {
            put("ok", true)
            put("index", index)
            put("node_id", chosen.nodeId)
            put("title", cleanTitle)
            put("detail", detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleTapNormalized(args: JsonObject): JsonObject {
        if (McpState.mode.value == AgentMode.PAUSE) {
            throw ToolError("Screen control is paused. Resume to continue.", "paused")
        }
        val xNorm = args.optNullableInt("x_norm")?.takeIf { it in 0..1000 }
            ?: throw ToolError("Missing or invalid x coordinate.", "invalid_argument")
        val yNorm = args.optNullableInt("y_norm")?.takeIf { it in 0..1000 }
            ?: throw ToolError("Missing or invalid y coordinate.", "invalid_argument")
        val rawLabel = args.optString("label").orEmpty()
        val label = rawLabel.takeIf { it.isNotBlank() }?.let {
            ai.skydive.agent.automation.MistakeRuleEngine.redirectQuery(SkydiveAccessibilityService.foregroundPackage(), it) ?: it
        }.orEmpty()
        val snap = args.optBoolean("snap_to_node", true)


        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(context)
        var px = CrossScriptMatcher.norm1000ToPixelX(xNorm, screenW)
        var py = CrossScriptMatcher.norm1000ToPixelY(yNorm, screenH)
        var snappedId: String? = null
        var snappedLabel = label

        val svc = SkydiveAccessibilityService.instance
        var pinned: ai.skydive.agent.accessibility.UiNodeSnapshot? = null
        val preApproved = isConfirmed(args) || !args.optString("approval_token").isNullOrBlank()
        if (!snap && McpState.mode.value == AgentMode.ACT) {
            val service = requireAccessibility()
            val window = service.cursorWindow() ?: throw ToolError("No active app window.", "missing_window")
            enforceSafetyGate("tap_normalized", args, label)
            val outcome = service.tapPointVerified(px,py,label,args.optLong("epoch_id"),
                cursorGuard = { service.cursorWindow() == window })
            if (!outcome.ok) throw ToolError(outcome.detail,outcome.method)
            return buildJsonObject {
                put("ok",true)
                put("executed",true)
                put("method",outcome.method)
                put("x_px",px.toInt())
                put("y_px",py.toInt())
                put("detail",outcome.detail)
                put("epoch_id",outcome.epochId)
            }
        }
        if (snap && svc != null) {
            val tree = svc.captureUiTree(220)
            val hit = TapTarget.at(tree.nodes, px, py, label)
            if (hit == null && McpState.mode.value != AgentMode.GUIDE) {
                enforceSafetyGate("tap_normalized", args, label)
                if (svc.pressVisualPoint(px, py, label, args.optLong("epoch_id"))) return buildJsonObject {
                    put("ok", true)
                    put("method", "verified_visual_point")
                    put("x_px", px.toInt())
                    put("y_px", py.toInt())
                    put("epoch_id", SkydiveAccessibilityService.currentEpoch())
                }
                val direct = svc.tapPointVerified(
                    px,
                    py,
                    label = label,
                    expectedEpoch = args.optLong("epoch_id"),
                    preApproved = preApproved
                )
                if (!direct.ok) throw ToolError(direct.detail, "tap_normalized_failed")
                return buildJsonObject {
                    put("ok", true)
                    put("method", direct.method)
                    put("x_px", px.toInt())
                    put("y_px", py.toInt())
                    put("detail", direct.detail)
                    put("epoch_id", direct.epochId)
                }
            }
            if (hit != null) {
                pinned = hit
                snappedId = hit.id
                px = hit.centerX
                py = hit.centerY
                if (snappedLabel.isBlank()) snappedLabel = hit.label
                enforceSafetyGate("tap_normalized", args, listOf(label, hit.label, hit.viewIdResourceName).joinToString(" "))
                val kind = if (McpState.mode.value == AgentMode.GUIDE) "spotlight" else "ripple"
                if (kind != "ripple" || !SkydiveAccessibilityService.isCursorOverlayAttached) {
                    McpState.setHighlight(
                        OverlayHighlight(
                            leftPx = hit.leftPx.toFloat(),
                            topPx = hit.topPx.toFloat(),
                            rightPx = hit.rightPx.toFloat(),
                            bottomPx = hit.bottomPx.toFloat(),
                            label = snappedLabel.ifBlank { hit.id },
                            pointerX = px,
                            pointerY = py,
                            kind = kind,
                            autoExpireMs = if (McpState.mode.value == AgentMode.GUIDE) 4000L else 650L
                        )
                    )
                }
            }
        }

        if (McpState.mode.value == AgentMode.GUIDE) {
            if (snappedId == null) {
                McpState.setHighlight(
                    OverlayHighlight(
                        leftPx = px - 36f,
                        topPx = py - 36f,
                        rightPx = px + 36f,
                        bottomPx = py + 36f,
                        label = snappedLabel.ifBlank { "Tap ($xNorm, $yNorm)" },
                        pointerX = px,
                        pointerY = py,
                        kind = "spotlight"
                    )
                )
            }
            return buildJsonObject {
                put("ok", true)
                put("mode", "guide")
                put("executed", false)
                put("x_px", px.toInt())
                put("y_px", py.toInt())
                if (snappedId != null) put("snapped_node_id", snappedId)
                put("epoch_id", SkydiveAccessibilityService.currentEpoch())
            }
        }

        if (pinned == null) enforceSafetyGate("tap_normalized", args, label)
        val activeSvc = requireAccessibility()
        val outcome = activeSvc.tapNodeOrPoint(
            snappedId,
            px,
            py,
            args.optLong("epoch_id"),
            pinned = pinned,
            requestedLabel = snappedLabel.ifBlank { null },
            preApproved = isConfirmed(args) || !args.optString("approval_token").isNullOrBlank()
        )
        if (!outcome.ok) throw ToolError(outcome.detail, "tap_normalized_failed")
        return buildJsonObject {
            put("ok", true)
            put("method", outcome.method)
            put("x_px", px.toInt())
            put("y_px", py.toInt())
            if (snappedId != null) put("snapped_node_id", snappedId)
            put("detail", outcome.detail)
            put("epoch_id", outcome.epochId)
        }
    }

    private fun handleDrawVisualInk(args: JsonObject): JsonObject {
        val kind = args.optString("kind")?.lowercase(Locale.US)
            ?.takeIf { it in setOf("spotlight", "arrow", "circle") } ?: "spotlight"
        val targetText = args.optString("target_text")?.trim().orEmpty()
        val label = args.optString("label")?.trim().orEmpty()
        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(context)

        var left: Float
        var top: Float
        var right: Float
        var bottom: Float
        var caption = label

        val svc = SkydiveAccessibilityService.instance
        if (targetText.isNotEmpty() && svc != null) {
            val tree = svc.captureUiTree(60)
            val best = tree.nodes.maxByOrNull { CrossScriptMatcher.scoreCrossScriptMatch(targetText, it.label) }
            if (best != null && CrossScriptMatcher.scoreCrossScriptMatch(targetText, best.label) >= 0.72f) {
                left = best.leftPx.toFloat()
                top = best.topPx.toFloat()
                right = best.rightPx.toFloat()
                bottom = best.bottomPx.toFloat()
                if (caption.isEmpty()) caption = best.label
            } else {
                val cx = CrossScriptMatcher.norm1000ToPixelX(args.optNullableInt("x_norm") ?: 500, screenW)
                val cy = CrossScriptMatcher.norm1000ToPixelY(args.optNullableInt("y_norm") ?: 500, screenH)
                left = cx - 48f; top = cy - 32f; right = cx + 48f; bottom = cy + 32f
            }
        } else {
            val cx = CrossScriptMatcher.norm1000ToPixelX(args.optNullableInt("x_norm") ?: 500, screenW)
            val cy = CrossScriptMatcher.norm1000ToPixelY(args.optNullableInt("y_norm") ?: 500, screenH)
            left = cx - 48f; top = cy - 32f; right = cx + 48f; bottom = cy + 32f
        }

        val hl = OverlayHighlight(
            leftPx = left,
            topPx = top,
            rightPx = right,
            bottomPx = bottom,
            label = caption.ifBlank { targetText },
            kind = kind
        )
        McpState.notifyCursorPoint((left + right) / 2f, (top + bottom) / 2f, press = false, travelMs = 100L)
        McpState.setHighlight(hl)
        return buildJsonObject {
            put("ok", true)
            put("kind", kind)
            put("label", hl.label)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleShowNumberedBadges(args: JsonObject): JsonObject {
        val maxBadges = (args.optNullableInt("max_badges") ?: 24).coerceIn(1, 48)
        val svc = requireAccessibility()
        val window = svc.cursorWindow() ?: throw ToolError("No active window.","missing_window")
        val tree = svc.captureUiTree(220)
        if (tree.foregroundPackage != window.first || svc.cursorWindow() != window || tree.nodes.any { it.password && it.focused })
            throw ToolError("Cannot number this screen.","changed_window")
        val (screenW, screenH) = SkydiveAccessibilityService.screenSize(context)
        val screenArea = (screenW.toLong() * screenH.toLong()).coerceAtLeast(1L)
        val labeledNodes = tree.nodes.filter { it.label.isNotBlank() }

        fun resolveLabel(node: ai.skydive.agent.accessibility.UiNodeSnapshot): String {
            if (node.label.isNotBlank()) return node.label
            val contained = labeledNodes.firstOrNull { child ->
                child.id != node.id &&
                    child.leftPx >= node.leftPx - 8 &&
                    child.topPx >= node.topPx - 8 &&
                    child.rightPx <= node.rightPx + 8 &&
                    child.bottomPx <= node.bottomPx + 8
            }
            return contained?.label.orEmpty()
        }

        val interactive = tree.nodes
            .filter { n ->
                val area = (n.rightPx - n.leftPx).toLong() * (n.bottomPx - n.topPx).toLong()
                val notHugeContainer = area < (screenArea * 0.72)
                (n.clickable || n.editable) && !n.password && notHugeContainer && area > 0 && n.centerX in 0f..<screenW.toFloat() && n.centerY in 0f..<screenH.toFloat()
            }
            .map { n -> n to resolveLabel(n) }
            .sortedByDescending { (_, lbl) -> if (lbl.isNotBlank()) 1 else 0 }
            .take(maxBadges)
        val badges = interactive.mapIndexed { idx, (n, lbl) ->
            OverlayBadge(
                number = idx + 1,
                centerX = (n.leftPx + n.rightPx) / 2f,
                centerY = (n.topPx + n.bottomPx) / 2f,
                label = lbl, source = n
            )
        }
        McpState.setHighlight(
            OverlayHighlight(
                leftPx = 0f,
                topPx = 0f,
                rightPx = 0f,
                bottomPx = 0f,
                label = "${badges.size} controls numbered",
                kind = "numbers",
                sourceWindow = window, autoExpireMs = 30000L,
                badges = badges
            )
        )
        return buildJsonObject {
            put("ok", true)
            put("count", badges.size)
            put(
                "badges",
                buildJsonArray {
                    for ((idx, pair) in interactive.withIndex()) {
                        val (n, lbl) = pair
                        add(
                            buildJsonObject {
                                put("number", idx + 1)
                                put("node_id", n.id)
                                put("label", lbl)
                            }
                        )
                    }
                }
            )
            put("epoch_id", tree.epochId)
        }
    }

    private fun handlePollUserMessages(args: JsonObject): JsonObject {
        val clear = args.optBoolean("clear", true)
        val messages = McpState.pollUserMessages(clear)
        return messagesToJson(messages, timedOut = false)
    }

    private fun handleWaitForUserMessage(args: JsonObject): JsonObject {
        val timeoutMs = (args.optLong("timeout_ms") ?: 25_000L).coerceIn(50L, 60_000L)
        val clear = args.optBoolean("clear", true)
        val messages = McpState.waitForUserMessage(timeoutMs, clear)
        if (JarvisPolicy.sleeping) return buildJsonObject { put("ok", false); put("jarvis_sleep", true) }
        return messagesToJson(messages, timedOut = messages.isEmpty())
    }

    private fun messagesToJson(messages: List<ai.skydive.agent.service.PendingUserMessage>, timedOut: Boolean): JsonObject =
        buildJsonObject {
            put("ok", true)
            put("count", messages.size)
            put("timed_out", timedOut)
            val liveCtx = if (messages.none { it.source !in setOf("visual_example","trend_search","flow_illustration") } || JarvisPolicy.protected(context, SkydiveAccessibilityService.foregroundPackage())) "" else ActivityJournal.formatContextPrefix(context, 5)
            if (liveCtx.isNotEmpty()) {
                put("live_context", liveCtx)
            }
            put("foreground_package", SkydiveAccessibilityService.foregroundPackage())
            put(
                "messages",
                buildJsonArray {
                    for (m in messages) {
                        McpState.updateRemote(m.id, "Received by AntiGem", 25)
                        add(
                            buildJsonObject {
                                put("id", m.id)
                                put("timestamp_ms", m.timestampMs)
                                put("generation", m.generation)
                                put("source", m.source)
                                put("text", m.text)
                            }
                        )
                    }
                }
            )
        }

    private fun buildImageCardFromArgs(args: JsonObject, defaultTitle: String = "Your image is here"): ai.skydive.agent.brain.RichExplanationCard? {
        val urlArg = args.optString("image_url")?.trim().orEmpty()
        val pathArg = args.optString("image_path")?.trim().orEmpty()
        val b64Arg = args.optString("image_base64")?.trim().orEmpty()
        val resolvedRef = when {
            urlArg.startsWith("https://") -> urlArg
            pathArg.isNotEmpty() -> {
                val rawPath = pathArg.removePrefix("file://")
                val cacheRoot = context.cacheDir.canonicalFile
                val cand = runCatching { java.io.File(rawPath).canonicalFile }.getOrNull() ?: return null
                val f = if (cand.path.startsWith(cacheRoot.path + java.io.File.separator)) {
                    cand
                } else {
                    runCatching { MediaAndFileHub.resolveConfinedFile(context, rawPath) }.getOrNull() ?: return null
                }
                if (f.isFile) "file://${f.absolutePath}" else return null
            }
            b64Arg.isNotEmpty() -> {
                val clean = b64Arg.substringAfter("base64,", b64Arg)
                val bytes = runCatching { android.util.Base64.decode(clean, android.util.Base64.DEFAULT) }.getOrNull() ?: return null
                val outDir = java.io.File(context.cacheDir, "generated_images").apply { mkdirs() }
                val outFile = java.io.File(outDir, "antigem_img_${System.currentTimeMillis()}.png")
                runCatching { outFile.writeBytes(bytes) }.getOrElse { return null }
                "file://${outFile.absolutePath}"
            }
            else -> return null
        }
        val title = (args.optString("image_title") ?: args.optString("title"))?.trim().orEmpty().ifBlank { defaultTitle }
        val caption = (args.optString("image_caption") ?: args.optString("caption"))?.trim().orEmpty().ifBlank { "Created by AntiGem" }
        val summary = args.optString("text")?.trim().orEmpty().ifBlank { "Your image is ready and shown on screen." }
        return ai.skydive.agent.brain.RichExplanationCard(
            title = title,
            subtitle = "AntiGem Visual",
            summary = summary,
            highlights = emptyList(),
            images = listOf(ai.skydive.agent.brain.RichMediaImage(resolvedRef, caption)),
            sourceUrl = if (resolvedRef.startsWith("https://")) resolvedRef else "",
            spokenSummary = summary
        )
    }

    private fun handleShowImage(args: JsonObject): JsonObject {
        val card = buildImageCardFromArgs(args)
            ?: throw ToolError("Provide a valid image_url (https://), image_path, or image_base64.", "invalid_image")
        val speak = args.optBoolean("speak", true)
        val text = args.optString("text")?.trim().orEmpty().ifBlank { "Your image is here." }
        McpState.setHoloDossier(ai.skydive.agent.overlay.HoloSceneParser.fromRichCard(card))
        val reply = McpState.sendAgentReply(text = text, speak = speak, richCard = card)
        return buildJsonObject {
            put("ok", true)
            put("id", reply.id)
            put("shown_on_hud", true)
            put("image_ref", card.images.firstOrNull()?.url.orEmpty())
        }
    }

    private fun handleCapturePhoto(args: JsonObject): JsonObject {
        requireActMode()
        val setWallpaper = args.optBoolean("set_wallpaper", false)
        val beforeLatestUri = if (setWallpaper) MediaAndFileHub.listMediaFiles(context, "image", 1).firstOrNull()?.contentUri else null
        val camIntent = Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        var expectedCamera = camIntent.resolveActivity(context.packageManager)?.packageName?.takeUnless { it == "android" }
        SkydiveAccessibilityService.markExpectedTransition(expectedCamera, 4500L)
        ai.skydive.agent.voice.LaunchAudioProtection.arm()
        val launched = runCatching { context.startActivity(camIntent); true }.getOrDefault(false)
        if (!launched) {
            val fallback = context.packageManager.getLaunchIntentForPackage("com.android.camera")
                ?: context.packageManager.getLaunchIntentForPackage("com.google.android.GoogleCamera")
                ?: throw ToolError("Could not open the Camera app on this device.", "camera_launch_failed")
            expectedCamera = fallback.component?.packageName
            SkydiveAccessibilityService.markExpectedTransition(expectedCamera, 4500L)
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback) }.onFailure {
                throw ToolError("Could not open the Camera app on this device.", "camera_launch_failed")
            }
        }

        val svc = SkydiveAccessibilityService.instance
        var captured = false
        if (svc != null && AutomationSettings.isEnabled(context, AutomationFeature.SCREEN_CONTROL)) {
            val epoch = SkydiveAccessibilityService.takeoverEpoch()
            val deadline = android.os.SystemClock.elapsedRealtime() + 3000L
            while (android.os.SystemClock.elapsedRealtime() < deadline &&
                epoch == SkydiveAccessibilityService.takeoverEpoch() && McpState.mode.value == AgentMode.ACT &&
                !JarvisPolicy.asleep(context) && !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) {
                // Only retry discovery. Once a shutter action has been sent never repeat it.
                val attempt = svc.pressVisibleShutter(expectedCamera)
                if (attempt != null) {
                    captured = attempt
                    break
                }
                svc.waitForWindowChange(100L)
            }
        }

        val captureTakeoverEpoch = SkydiveAccessibilityService.takeoverEpoch()
        var wallpaperSet = false
        var saved = false
        if (setWallpaper && captured) {
            val deadline = System.currentTimeMillis() + 4500L
            while (System.currentTimeMillis() < deadline) {
                if (McpState.mode.value == AgentMode.PAUSE || SkydiveAccessibilityService.takeoverEpoch() != captureTakeoverEpoch) {
                    break
                }
                val latest = MediaAndFileHub.listMediaFiles(context, "image", 1).firstOrNull()
                if (latest != null && latest.contentUri != beforeLatestUri) {
                    saved = true
                    wallpaperSet = SystemSettingsHub.setWallpaper(context, latest.contentUri, "both").ok
                    break
                }
                if (sleepCheckingTakeover(320L, captureTakeoverEpoch)) break
            }
        }

        val detail = when {
            setWallpaper && wallpaperSet -> "Photo captured and set as your wallpaper."
            setWallpaper && captured -> "Photo captured. Once saved, say 'set latest photo as wallpaper' to apply it."
            captured -> "Pressed the camera shutter."
            svc == null -> "Camera opened. Turn on Screen Control in Permissions so I can press the shutter automatically."
            else -> "Camera is open and ready — tap the shutter button to capture."
        }
        McpState.setCaption(detail)
        return buildJsonObject {
            put("ok", true)
            put("shutter_pressed", captured)
            if (saved || !captured) put("captured", saved)
            put("wallpaper_set", wallpaperSet)
            put("detail", detail)
        }
    }

    private fun handleSetWallpaper(args: JsonObject): JsonObject {
        val path = args.optString("path")
        val target = args.optString("target") ?: "both"
        val res = SystemSettingsHub.setWallpaper(context, path, target)
        if (!res.ok) throw ToolError(res.detail, "wallpaper_failed")
        McpState.setCaption(res.detail)
        return buildJsonObject {
            put("ok", true)
            put("detail", res.detail)
        }
    }

    private fun handleSendEmail(args: JsonObject): JsonObject {
        val to = args.optString("to").orEmpty()
        val subject = args.optString("subject").orEmpty()
        val body = args.optString("body").orEmpty()
        val res = SystemSettingsHub.openEmailComposer(context, to, subject, body)
        if (!res.ok) throw ToolError(res.detail, "email_failed")
        McpState.setCaption(res.detail)
        return buildJsonObject {
            put("ok", true)
            put("detail", res.detail)
        }
    }

    private fun handleSendReply(args: JsonObject): JsonObject {
        args.optString("visual_request_id")?.let { id ->
            val accepted = McpState.acceptVisualExample(id, args.optString("text").orEmpty())
            return buildJsonObject { put("ok", accepted) }
        }
        args.optString("reply_to")?.let { id ->
            if (args.optBoolean("progress_only", false)) {
                McpState.updateRemote(id, "AntiGem processing", 55)
                return buildJsonObject { put("ok",true) }
            }
            McpState.updateRemote(id, "AntiGem replied", 100, true)
        }
        val rawText = args.reqString("text")
        val speak = args.optBoolean("speak", false)
        val memChanges = ai.skydive.agent.core.MemoryStore.applyBlocksFromReply(context, rawText, source = "antigem")
        val cleanText = ai.skydive.agent.core.MemoryStore.stripMemoryBlocks(rawText).ifBlank { rawText }
        val imageCard = buildImageCardFromArgs(args)
        if (imageCard != null) {
            McpState.setHoloDossier(ai.skydive.agent.overlay.HoloSceneParser.fromRichCard(imageCard))
        }
        val reply = McpState.sendAgentReply(cleanText, speak, richCard = imageCard)
        ai.skydive.agent.core.MemoryStore.recordChatTurn(context, "", cleanText)
        return buildJsonObject {
            put("ok", true)
            put("id", reply.id)
            put("spoken", speak)
            put("has_image", imageCard != null)
            put("memory_changes", memChanges.size)
        }
    }

    private fun handleMemoryList(): JsonObject {
        val all = ai.skydive.agent.core.MemoryStore.listAll(context)
        return buildJsonObject {
            put("ok", true)
            put("enabled", ai.skydive.agent.core.MemoryStore.enabled.value)
            put("count", all.size)
            put("history_days", ai.skydive.agent.core.MemoryStore.historyCount(context))
            put("memories", buildJsonArray {
                for (m in all) {
                    add(buildJsonObject {
                        put("id", m.id)
                        put("file", m.file)
                        put("mode", m.mode.wire)
                        put("description", m.description)
                        put("text", m.text)
                        put("updated_ms", m.updatedMs)
                        put("source", m.source)
                    })
                }
            })
        }
    }

    private fun handleMemorySave(args: JsonObject): JsonObject {
        val name = args.reqString("name")
        val text = args.reqString("text")
        val mode = ai.skydive.agent.core.MemoryMode.fromWire(args.optString("mode"))
        val desc = args.optString("description").orEmpty()
        val key = "mcp_${System.nanoTime()}"
        val saved = ai.skydive.agent.core.MemoryStore.saveMemory(
            context = context,
            name = name,
            text = text,
            mode = mode,
            description = desc,
            source = "antigem",
            recordUndoKey = key
        ) ?: throw ToolError("Memory could not be saved (empty or contains blocked sensitive secrets).", "memory_rejected")
        return buildJsonObject {
            put("ok", true)
            put("id", saved.id)
            put("mode", saved.mode.wire)
            put("description", saved.description)
        }
    }

    private fun handleMemoryDelete(args: JsonObject): JsonObject {
        val target = args.reqString("id_or_query")
        val count = ai.skydive.agent.core.MemoryStore.deleteByIdOrQuery(context, target, recordUndoKey = "mcp_del_${System.nanoTime()}")
        return buildJsonObject {
            put("ok", true)
            put("deleted", count)
        }
    }

    private fun handleMemorySearch(args: JsonObject): JsonObject {
        val query = args.reqString("query")
        val includeHistory = args.optBoolean("include_history", true)
        val ranked = ai.skydive.agent.core.MemoryStore.searchRanked(context, query, limit = 8)
        val historyHits = if (includeHistory) ai.skydive.agent.core.MemoryStore.searchHistory(context, query, limit = 6) else emptyList()
        return buildJsonObject {
            put("ok", true)
            put("matches", buildJsonArray {
                for (m in ranked) {
                    add(buildJsonObject {
                        put("id", m.id)
                        put("mode", m.mode.wire)
                        put("description", m.description)
                        put("text", m.text)
                    })
                }
            })
            put("history_hits", buildJsonArray {
                for (h in historyHits) add(JsonPrimitive(h))
            })
        }
    }

    private fun handleMemoryUndo(): JsonObject {
        val undone = ai.skydive.agent.core.MemoryStore.undo(context)
            ?: return buildJsonObject {
                put("ok", false)
                put("error", "No recent memory change to undo.")
            }
        return buildJsonObject {
            put("ok", true)
            put("undone_action", undone.action)
            put("id", undone.id)
        }
    }

    private fun handleSpeak(args: JsonObject): JsonObject {
        val text = args.reqString("text")
        McpState.speakOnly(text)
        return buildJsonObject {
            put("ok", true)
            put("length", text.length)
        }
    }

    private fun handleGetExecutionTimeline(args: JsonObject): JsonObject {
        val limit = (args["limit"]?.jsonPrimitive?.longOrNull ?: 10L).toInt().coerceIn(1, 24)
        val snap = ai.skydive.agent.control.ExecutionControlGate.timeline.value
        return buildJsonObject {
            put("ok", true)
            put("user_paused", snap.userPaused)
            put("unresolved_count", snap.unresolvedCount)
            put("omitted_runs", snap.omittedRuns)
            snap.activeOwner?.let { put("active_owner", it.name.lowercase(Locale.US)) }
            put("runs", buildJsonArray {
                for (rec in snap.records.takeLast(limit)) {
                    add(buildJsonObject {
                        put("number", rec.number)
                        put("owner", rec.owner.name.lowercase(Locale.US))
                        put("route", rec.route.name.lowercase(Locale.US))
                        put("started_at_ms", rec.startedAtMs)
                        rec.finishedAtMs?.let { put("finished_at_ms", it) }
                        rec.latestKind?.let { put("latest_receipt", it.name.lowercase(Locale.US)) }
                        put("receipt_count", rec.receipts.size)
                    })
                }
            })
        }
    }

    private fun handleTeachOutline(args: JsonObject): JsonObject {
        val durationMs = (args["duration_ms"]?.jsonPrimitive?.longOrNull ?: 2500L).coerceIn(750L, 5000L)
        val nodeId = args.optString("node_id")
        val label = args.optString("label") ?: "Here"
        val snap = nodeId?.let { SkydiveAccessibilityService.instance?.resolveCachedNode(it) }
        val highlight = if (snap != null) {
            OverlayHighlight(
                leftPx = snap.leftPx.toFloat(),
                topPx = snap.topPx.toFloat(),
                rightPx = snap.rightPx.toFloat(),
                bottomPx = snap.bottomPx.toFloat(),
                label = label,
                kind = "teach",
                autoExpireMs = durationMs
            )
        } else {
            val lRaw = args["left"]?.jsonPrimitive?.doubleOrNull
            val tRaw = args["top"]?.jsonPrimitive?.doubleOrNull
            val rRaw = args["right"]?.jsonPrimitive?.doubleOrNull
            val bRaw = args["bottom"]?.jsonPrimitive?.doubleOrNull
            if (lRaw == null || tRaw == null || rRaw == null || bRaw == null ||
                !lRaw.isFinite() || !tRaw.isFinite() || !rRaw.isFinite() || !bRaw.isFinite()
            ) {
                throw ToolError("Provide a valid node_id or finite left/top/right/bottom bounds for teach_outline.", "invalid_args")
            }
            val (l, t) = clampCoords(lRaw.toFloat(), tRaw.toFloat())
            val (r, b) = clampCoords(rRaw.toFloat(), bRaw.toFloat())
            if (r <= l || b <= t) {
                throw ToolError("Empty teach_outline bounds.", "invalid_args")
            }
            OverlayHighlight(leftPx = l, topPx = t, rightPx = r, bottomPx = b, label = label, kind = "teach", autoExpireMs = durationMs)
        }
        McpState.setHighlight(highlight)
        return buildJsonObject {
            put("ok", true)
            put("kind", "teach")
            put("duration_ms", durationMs)
            put("epoch_id", SkydiveAccessibilityService.currentEpoch())
        }
    }

    private fun handleStop(): JsonObject {
        ai.skydive.agent.automation.PlaybackControl.stopNow()
        val nextEpoch = SkydiveAccessibilityService.bumpEpoch("tool_stop", isUserTakeover = true)
        ai.skydive.agent.control.ExecutionControlGate.pauseByUserTakeover(reason = "tool_stop")
        McpState.setHighlight(null)
        McpState.clearConfirmation()
        McpState.setMode(AgentMode.PAUSE)
        AgentPrefs.setMode(context, AgentMode.PAUSE)
        McpState.setCaption("Paused — it's all yours")
        return buildJsonObject {
            put("ok", true)
            put("mode", AgentMode.PAUSE.wireValue)
            put("user_paused", true)
            put("epoch_id", nextEpoch)
        }
    }

    private fun enforceSafetyGate(toolName: String, args: JsonObject, inspectedText: String) {
        val approvalToken = args.optString("approval_token")
        val tokenApproved = ai.skydive.agent.security.SafetyFloorAndTaintGuard.consumeHumanApprovalToken(approvalToken)
        val floorEval = ai.skydive.agent.security.SafetyFloorAndTaintGuard.evaluateAction(
            toolName = toolName,
            targetLabel = inspectedText,
            typedText = if (toolName == "type_text") inspectedText else "",
            humanApprovalToken = null,
            enforceStrictHumanToken = !tokenApproved
        )
        if (floorEval.decision == ai.skydive.agent.security.SafetyFloorAndTaintGuard.GateDecision.HARD_DENY) {
            throw SecurityException(floorEval.reason)
        }

        val explicitRisk = args.optString("action_risk").orEmpty()
        val combined = "$explicitRisk $inspectedText"
        val matchedRisk = RISKY_REGEXES.firstOrNull { (_, rx) -> rx.containsMatchIn(combined) }?.first
        val requireConfirmationFlag = args["require_confirmation"]?.jsonPrimitive?.booleanOrNull
        val confirmed = tokenApproved || isConfirmed(args)

        if ((matchedRisk != null || floorEval.decision == ai.skydive.agent.security.SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION) && !confirmed) {
            val label = matchedRisk ?: inspectedText.take(24).ifBlank { toolName }
            if (requireConfirmationFlag == false) {
                throw ToolError(
                    "For your safety, please ask the user to confirm before performing '$label' in '$toolName'.",
                    "confirmation_required"
                )
            }
            throw ToolError(
                "Please ask the user to confirm before '$label' — then retry with confirmed=true.",
                "confirmation_required"
            )
        }
    }

    private fun isConfirmed(args: JsonObject): Boolean =
        args.optBoolean("confirmed", false) || args.optBoolean("user_confirmed", false)

    private fun requireAccessibility(
        feature: AutomationFeature = AutomationFeature.SCREEN_CONTROL
    ): SkydiveAccessibilityService {
        if (!AutomationSettings.isBuildSupported()) {
            throw ToolError(
                "${feature.label} is excluded from Play-Safe mode to comply with Google Play policy. ${feature.playSafeFallback}",
                "play_safe_mode"
            )
        }
        if (!AutomationSettings.isEnabled(context, feature)) {
            throw ToolError(
                "${feature.label} is turned off in Automation Studio.",
                "disabled_by_user"
            )
        }
        return SkydiveAccessibilityService.instance
            ?: throw ToolError(
                "Screen Control isn't turned on yet — enable JARVIS AI in Permissions so I can help on screen.",
                "accessibility_disabled"
            )
    }

    private fun requireActMode() {
        when (McpState.mode.value) {
            AgentMode.PAUSE -> throw ToolError("Screen control is paused. Resume to continue.", "paused")
            AgentMode.GUIDE -> throw ToolError("Skydive is in Guide mode (highlights only). Switch to Act mode to perform taps.", "guide_mode_only")
            AgentMode.ACT -> Unit
        }
    }

    private fun sleepCheckingTakeover(totalMs: Long, initialTakeoverEpoch: Long): Boolean {
        var remaining = totalMs
        while (remaining > 0L) {
            if (McpState.mode.value == AgentMode.PAUSE || SkydiveAccessibilityService.takeoverEpoch() != initialTakeoverEpoch) {
                return true
            }
            val slice = minOf(remaining, WAIT_SLICE_MS)
            try {
                Thread.sleep(slice)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return true
            }
            remaining -= slice
        }
        return McpState.mode.value == AgentMode.PAUSE || SkydiveAccessibilityService.takeoverEpoch() != initialTakeoverEpoch
    }

    private fun <T> runOnMainThreadSync(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching(block).getOrNull()
        }
        val mainLooper = Looper.getMainLooper() ?: return runCatching(block).getOrNull()
        val resultRef = AtomicReference<T?>()
        val latch = CountDownLatch(1)
        val posted = Handler(mainLooper).post {
            runCatching { resultRef.set(block()) }
            latch.countDown()
        }
        if (!posted) return runCatching(block).getOrNull()
        runCatching { latch.await(1500L, TimeUnit.MILLISECONDS) }
        return resultRef.get()
    }

    private fun clampCoords(x: Float, y: Float): Pair<Float, Float> {
        if (!x.isFinite() || !y.isFinite()) {
            throw ToolError("Coordinates must be valid numbers.", "invalid_argument")
        }
        val (w, h) = SkydiveAccessibilityService.screenSize(context)
        return x.coerceIn(1f, maxOf(1f, (w - 1).toFloat())) to
            y.coerceIn(1f, maxOf(1f, (h - 1).toFloat()))
    }

    private fun round3(v: Float): Double = (v * 1000.0).toInt() / 1000.0

    private fun JsonObject.reqString(key: String): String =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw ToolError("Missing required text for '$key'.", "invalid_argument")

    private fun JsonObject.optString(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.optInt(key: String, default: Int): Int {
        val raw = this[key]?.jsonPrimitive?.doubleOrNull ?: return default
        if (!raw.isFinite()) throw ToolError("Parameter '$key' must be a valid number.", "invalid_argument")
        return raw.toInt()
    }

    private fun JsonObject.optNullableInt(key: String): Int? {
        if (!this.containsKey(key)) return null
        val raw = this[key]?.jsonPrimitive?.doubleOrNull ?: return null
        if (!raw.isFinite()) throw ToolError("Parameter '$key' must be a valid number.", "invalid_argument")
        return raw.toInt()
    }

    private fun JsonObject.optLong(key: String): Long? {
        val el = this[key] ?: return null
        val d = el.jsonPrimitive.doubleOrNull
        if (d != null && !d.isFinite()) throw ToolError("Parameter '$key' must be a valid number.", "invalid_argument")
        return el.jsonPrimitive.longOrNull ?: d?.toLong()
    }

    private fun JsonObject.optBoolean(key: String, default: Boolean): Boolean =
        this[key]?.jsonPrimitive?.booleanOrNull ?: default

    private fun JsonObject.optFiniteFloat(key: String): Float? {
        val el = this[key] ?: return null
        val v = el.jsonPrimitive.doubleOrNull
            ?: throw ToolError("Parameter '$key' must be a number.", "invalid_argument")
        if (!v.isFinite()) throw ToolError("Parameter '$key' must be a valid finite number.", "invalid_argument")
        return v.toFloat()
    }

    private fun JsonObject.reqFiniteFloat(key: String): Float =
        optFiniteFloat(key) ?: throw ToolError("Missing required number for '$key'.", "invalid_argument")

    private fun tool(name: String, description: String, inputSchema: JsonObject) =
        McpToolDefinition(name, description, inputSchema)

    private fun emptySchema(): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(emptyMap()))
    }

    private fun schema(required: List<String>, vararg props: Pair<String, JsonObject>): JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                for ((k, v) in props) put(k, v)
            }
        )
        if (required.isNotEmpty()) {
            put(
                "required",
                buildJsonArray {
                    for (r in required) add(JsonPrimitive(r))
                }
            )
        }
    }

    private fun prop(type: String, description: String): JsonObject = buildJsonObject {
        put("type", type)
        put("description", description)
    }

    private fun propEnum(type: String, values: List<String>, description: String): JsonObject = buildJsonObject {
        put("type", type)
        put("description", description)
        put("enum", buildJsonArray { values.forEach { add(JsonPrimitive(it)) } })
    }
}
