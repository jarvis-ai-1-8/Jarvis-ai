package ai.skydive.agent.core

import android.content.Context
import android.content.SharedPreferences
import ai.skydive.agent.BuildConfig
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Single source of truth for per-feature opt-in automation toggles and timing settings.
 *
 * Google Play compliance:
 * - On `playStore` and `voiceLite` builds (`BuildConfig.ENABLE_SCREEN_CONTROL == false`),
 *   all restricted autonomous capabilities evaluate to unavailable & disabled at compile/runtime.
 *   Safe user-initiated intents (Dialer via ACTION_DIAL, SMS draft via smsto:, WhatsApp/Messenger
 *   share drafts, app launches, timers, alarms, clipboard, torch, volume, media) remain available.
 * - On `sideload` builds (`BuildConfig.ENABLE_SCREEN_CONTROL == true`), every restricted capability
 *   is independently opt-in and can be toggled on/off anytime without revoking OS permissions.
 */
enum class AutomationFeature(
    val key: String,
    val label: String,
    val shortLabel: String,
    val subtitle: String,
    val playSafeFallback: String
) {
    SCREEN_CONTROL(
        key = "screen_control",
        label = "Screen Reading & Tapping",
        shortLabel = "Screen Tap",
        subtitle = "Read UI tree, OCR, tap, long-press, double-tap, pinch zoom, type & paste",
        playSafeFallback = "Use in-app photo/text sharing & OCR on selected images"
    ),
    AUTO_SCROLL(
        key = "auto_scroll",
        label = "Automatic Scrolling",
        shortLabel = "Auto-Scroll",
        subtitle = "Hands-free continuous scrolling (up/down/left/right) with instant touch takeover",
        playSafeFallback = "Manual scrolling inside apps"
    ),
    REELS_AUTOMATION(
        key = "reels_automation",
        label = "Instagram Reels & Shorts Pilot",
        shortLabel = "Reels Pilot",
        subtitle = "Auto-advance Reels, Shorts, TikTok & Facebook Reels when playback ends",
        playSafeFallback = "Opens Reels / Shorts / TikTok directly for manual viewing"
    ),
    MESSENGER_AUTOMATION(
        key = "messenger_automation",
        label = "Messenger & Social Chat Automation",
        shortLabel = "Social Chat",
        subtitle = "Open Messenger, WhatsApp, Instagram DM & Telegram chats, read DMs & draft/send",
        playSafeFallback = "Opens pre-filled WhatsApp/share drafts so you tap Send"
    ),
    NOTIFICATION_REPLIES(
        key = "notification_replies",
        label = "Notification Reading & Replies",
        shortLabel = "Notif Replies",
        subtitle = "Read/summarize unread alerts, clear dismissible alerts & reply inline via RemoteInput",
        playSafeFallback = "Shows JARVIS AI's own ongoing call/connection status only"
    ),
    FLOATING_OVERLAY_HUD(
        key = "floating_overlay_hud",
        label = "Floating Companion HUD",
        shortLabel = "Floating HUD",
        subtitle = "Floating animated robot icon over other apps with quick-action drawer & Stop pill",
        playSafeFallback = "Uses Picture-in-Picture window during active live calls"
    ),
    DIRECT_CALLS_SMS(
        key = "direct_calls_sms",
        label = "Direct Calls & SMS",
        shortLabel = "Calls & SMS",
        subtitle = "Confirmed direct calling, speakerphone option & direct SMS send",
        playSafeFallback = "Pre-fills Dialer (ACTION_DIAL) and Messages (smsto:) with saved aliases"
    ),
    AUTO_SKIP_ADS(
        key = "auto_skip_ads",
        label = "Automatic Ad Skipping",
        shortLabel = "Skip Ads",
        subtitle = "Auto-tap safe Skip / Skip Ad / promo dismiss buttons in YouTube & media apps",
        playSafeFallback = "Unavailable in Play-Safe mode (no Accessibility permission)"
    );

    companion object {
        fun fromKey(raw: String?): AutomationFeature? {
            val clean = raw?.trim()?.lowercase()?.replace('-', '_') ?: return null
            return entries.firstOrNull {
                it.key == clean || it.name.lowercase() == clean
            }
        }
    }
}

object AutomationSettings {

    private const val PREF_PREFIX = "auto_feat_"
    private const val KEY_AUTO_SCROLL_INTERVAL_MS = "auto_scroll_interval_ms"
    private const val KEY_AUTO_SCROLL_DIRECTION = "auto_scroll_direction"
    private const val KEY_REELS_AUTO_LOOP = "reels_auto_loop"
    private const val KEY_CALL_SPEAKERPHONE = "call_speakerphone_default"

    const val DEFAULT_SCROLL_INTERVAL_MS = 2_600L
    const val MIN_SCROLL_INTERVAL_MS = 700L
    const val MAX_SCROLL_INTERVAL_MS = 12_000L


    val VALID_SCROLL_DIRECTIONS: Set<String> = setOf("down", "up", "left", "right")

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(AgentPrefs.PREFS_NAME, Context.MODE_PRIVATE)

    /** True only on builds compiled with screen-control automation support (`sideload`). */
    fun isBuildSupported(): Boolean = BuildConfig.ENABLE_SCREEN_CONTROL

    fun isAvailableInBuild(feature: AutomationFeature): Boolean = BuildConfig.ENABLE_SCREEN_CONTROL

    fun isEnabled(context: Context, feature: AutomationFeature): Boolean {
        if (!isAvailableInBuild(feature)) return false
        return if (feature == AutomationFeature.AUTO_SKIP_ADS) {
            AgentPrefs.isAutoSkipAdsEnabled(context)
        } else {
            prefs(context).getBoolean(PREF_PREFIX + feature.key, true)
        }
    }

    /**
     * Updates a toggle. Returns false if the current build flavor disallows restricted automation
     * (i.e. `playStore` or `voiceLite`).
     */
    fun setEnabled(context: Context, feature: AutomationFeature, enabled: Boolean): Boolean {
        if (!isAvailableInBuild(feature)) return false
        if (feature == AutomationFeature.AUTO_SKIP_ADS) {
            AgentPrefs.setAutoSkipAdsEnabled(context, enabled)
        } else {
            prefs(context).edit().putBoolean(PREF_PREFIX + feature.key, enabled).apply()
        }
        return true
    }

    fun getAutoScrollIntervalMs(context: Context): Long =
        prefs(context).getLong(KEY_AUTO_SCROLL_INTERVAL_MS, DEFAULT_SCROLL_INTERVAL_MS)
            .coerceIn(MIN_SCROLL_INTERVAL_MS, MAX_SCROLL_INTERVAL_MS)

    fun setAutoScrollIntervalMs(context: Context, intervalMs: Long) {
        prefs(context).edit()
            .putLong(KEY_AUTO_SCROLL_INTERVAL_MS, intervalMs.coerceIn(MIN_SCROLL_INTERVAL_MS, MAX_SCROLL_INTERVAL_MS))
            .apply()
    }

    fun getAutoScrollDirection(context: Context): String {
        val raw = prefs(context).getString(KEY_AUTO_SCROLL_DIRECTION, "down")?.trim()?.lowercase().orEmpty()
        return if (raw in VALID_SCROLL_DIRECTIONS) raw else "down"
    }

    fun setAutoScrollDirection(context: Context, direction: String) {
        val clean = direction.trim().lowercase().takeIf { it in VALID_SCROLL_DIRECTIONS } ?: "down"
        prefs(context).edit().putString(KEY_AUTO_SCROLL_DIRECTION, clean).apply()
    }

    fun isReelsAutoLoop(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REELS_AUTO_LOOP, true)

    fun setReelsAutoLoop(context: Context, loop: Boolean) {
        prefs(context).edit().putBoolean(KEY_REELS_AUTO_LOOP, loop).apply()
    }

    fun isCallSpeakerphoneDefault(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CALL_SPEAKERPHONE, false)

    fun setCallSpeakerphoneDefault(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALL_SPEAKERPHONE, enabled).apply()
    }

    fun snapshotMap(context: Context): Map<AutomationFeature, Boolean> =
        AutomationFeature.entries.associateWith { isEnabled(context, it) }

    fun toJsonSummary(context: Context): JsonObject = buildJsonObject {
        put("edition", if (isBuildSupported()) "full_automation_sideload" else "play_safe")
        put("screen_control_build", isBuildSupported())
        put("features", buildJsonObject {
            for (feature in AutomationFeature.entries) {
                put(feature.key, isEnabled(context, feature))
            }
        })
        put("auto_scroll_interval_ms", getAutoScrollIntervalMs(context))
        put("auto_scroll_direction", getAutoScrollDirection(context))
        put("reels_advance_mode", "playback_completion")
        put("reels_auto_loop", isReelsAutoLoop(context))
        put("call_speakerphone_default", isCallSpeakerphoneDefault(context))
        put("play_safe_actions", "dialer_call, sms_draft, whatsapp_draft, social_share_draft, open_reels, timers, alarms, clipboard, torch, volume, media")
    }
}
