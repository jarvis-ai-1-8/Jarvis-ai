package ai.skydive.agent.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.SecureRandom

enum class AgentMode(val wireValue: String) {
    GUIDE("guide"),
    ACT("act"),
    PAUSE("pause");

    companion object {
        fun fromWire(raw: String?): AgentMode = when (raw?.trim()?.lowercase()) {
            "guide", "visual", "visual_guide" -> GUIDE
            "act", "assist", "smooth_assist", "autopilot" -> ACT
            "pause", "stop" -> PAUSE
            else -> ACT
        }
    }
}

enum class BrainProviderType(val wireValue: String, val displayLabel: String) {
    GEMINI_FREE("gemini_free", "Gemini Free API (AI Studio)"),
    OPENROUTER_FREE("openrouter_free", "OpenRouter Free (28+ Models)"),
    GROQ_FREE("groq_free", "Groq Ultra-Fast Free"),
    LOCAL_OPENAI("local_openai", "Local On-Device / AntiGem / Ollama");

    companion object {
        fun fromWire(raw: String?): BrainProviderType =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: GEMINI_FREE
    }
}

/**
 * App-private preferences for Skydive 3.0 ("Jarvis Edition"):
 * - Supports 100% Free ($0) Hybrid Brain providers (Google AI Studio Free Tier, OpenRouter Free,
 *   Groq Free, or Local On-Device / AntiGem / Ollama HTTP endpoint on 127.0.0.1).
 * - Stores Play-Store-required standalone Prominent Accessibility Disclosure acceptance.
 * - Stores Light / Dark theme preference and user first name for warm friend-like conversation.
 */
object AgentPrefs {

    internal const val PREFS_NAME = "skydive_agent_prefs"
    private const val KEY_TOKEN = "mcp_bearer_token"
    private const val KEY_PORT = "mcp_port"
    private const val KEY_MODE = "agent_mode"
    private const val KEY_VOICE_LANGUAGE = "voice_language"
    private const val KEY_SETUP_COMPLETE = "onboarding_setup_complete"
    private const val KEY_MCP_PAIRED_ONCE = "mcp_paired_once"
    private const val KEY_ANTIGEM_SKIPPED_ONCE = "antigem_skipped_once"
    private const val KEY_PERMS_DONE_ONCE = "permissions_completed_once"
    private const val KEY_VOICE_SETUP_DONE_ONCE = "voice_setup_done_once"
    private const val KEY_AUTO_SKIP_ADS = "auto_skip_ads_enabled"
    private const val KEY_A11Y_DISCLOSURE_ACCEPTED = "a11y_prominent_disclosure_accepted"
    private const val KEY_DARK_THEME_MODE = "dark_theme_mode" // "system", "light", "dark"
    private const val KEY_USER_NAME = "user_display_name"
    private const val KEY_OWNER_ROLE = "owner_role_what_we_do"
    private const val KEY_CUSTOM_INSTRUCTIONS = "owner_custom_instructions"
    private const val KEY_BRAIN_PROVIDER = "hybrid_brain_provider"
    private const val KEY_BRAIN_API_KEY = "hybrid_brain_api_key"
    private const val KEY_DEDICATED_GEMINI_API_KEY = "dedicated_gemini_api_key"
    private const val KEY_REDDIT_OAUTH_TOKEN = "reddit_oauth_token"
    private const val KEY_RAPIDAPI_KEY = "rapidapi_key"
    private const val KEY_RAPIDAPI_HOST = "rapidapi_host"
    private const val KEY_RAPIDAPI_ENDPOINT = "rapidapi_endpoint"
    private const val KEY_SPEAK_STARTUP_GREETING = "speak_startup_greeting"
    private const val KEY_SPEAK_IDLE_CHECKIN = "speak_idle_checkin"
    private const val KEY_BRAIN_MODEL = "hybrid_brain_model"
    private const val KEY_LOCAL_LLM_URL = "local_llm_base_url"
    private const val KEY_CLOUD_NEURAL_TTS = "cloud_neural_tts_enabled"
    private const val KEY_CARTESIA_ENABLED = "cartesia_tts_enabled"
    private const val KEY_CARTESIA_API_KEY = "cartesia_api_key"
    private const val KEY_CARTESIA_VOICE_ID = "cartesia_voice_id"
    private const val KEY_CARTESIA_VOICE_NAME = "cartesia_voice_name"
    private const val KEY_CARTESIA_MODEL_ID = "cartesia_model_id"
    private const val KEY_CARTESIA_SPEED = "cartesia_speed"
    private const val KEY_CARTESIA_VOLUME = "cartesia_volume"
    private const val KEY_GEMINI_VOICE_NAME = "gemini_tts_voice_name"
    private const val KEY_ACTIVE_VOICE_PROVIDER = "active_voice_provider" // "auto", "local_tts", "cartesia", "gemini", "offline"
    private const val KEY_LOCAL_TTS_URL = "local_neural_tts_url"
    private const val KEY_LOCAL_TTS_VOICE = "local_neural_tts_voice"
    private const val KEY_YOUTUBE_CHANNEL_URL = "contact_youtube_channel_url"
    private const val KEY_WHATSAPP_CHANNEL_URL = "contact_whatsapp_channel_url"

    const val DEFAULT_YOUTUBE_CHANNEL_URL = ""
    const val DEFAULT_WHATSAPP_CHANNEL_URL = ""
    private const val KEY_JARVIS_CHARACTER = "jarvis_character" // "aero", "nova", "lumi", "pulse"
    private const val KEY_ON_DEVICE_MODEL_ID = "on_device_litertlm_model_id"
    private const val KEY_ON_DEVICE_BACKEND = "on_device_litertlm_backend" // "gpu" or "cpu"
    private const val KEY_ON_DEVICE_ENABLED = "on_device_litertlm_enabled"
    private const val KEY_AUTO_HOLO_HUD = "auto_holo_hud_enabled"
    private const val KEY_HANDS_FREE_QUICK_SEND = "hands_free_quick_send"
    private const val KEY_VOICE_IDLE_PROMPT_MS = "voice_idle_prompt_ms"
    const val DEFAULT_VOICE_IDLE_PROMPT_MS = 30_000L
    private const val KEY_COLOR_PALETTE = "ui_color_palette" // "winged_visor", "cobalt", "jade", "paper", "slate"
    private const val KEY_FONT_PRESET = "ui_font_preset" // "modern", "editorial", "studio", "hud"

    const val DEFAULT_COLOR_PALETTE = "winged_visor"
    const val DEFAULT_FONT_PRESET = "modern"
    val COLOR_PALETTE_IDS: Set<String> = setOf("winged_visor", "cobalt", "jade", "paper", "slate")
    val FONT_PRESET_IDS: Set<String> = setOf("modern", "editorial", "studio", "hud")

    const val DEFAULT_JARVIS_CHARACTER = "aura"
    val JARVIS_CHARACTERS: List<Triple<String, String, String>> = listOf(
        Triple("aura", "AURA 3D", "Ceramic glass bot"),
        Triple("winged_visor", "Winged Visor 3D", "Cyber-falcon crest"),
        Triple("aero", "Aero 3D", "Amber drone explorer"),
        Triple("nova", "Nova 3D", "Cat-ear porcelain pet"),
        Triple("lumi", "Lumi 3D", "Crystal astrolabe orb"),
        Triple("pulse", "Pulse 3D", "Titanium hover mecha")
    )

    const val LOOPBACK_HOST = "127.0.0.1"
    // Avoid port 8765 (occupied by AntiGem's Ultimate3DStudioMCP on some devices)
    const val DEFAULT_PORT = 8789
    val FALLBACK_PORTS: List<Int> = (8789..8799).toList()
    const val DEFAULT_LOCAL_LLM_URL = "http://127.0.0.1:11434/v1/chat/completions"
    const val DEFAULT_CARTESIA_MODEL_ID = "sonic-3.6"
    const val DEFAULT_CARTESIA_SPEED = 1.0f
    const val DEFAULT_CARTESIA_VOLUME = 1.0f
    const val DEFAULT_GEMINI_VOICE = "Zephyr"
    private const val TOKEN_PREFIX = "sk_"
    private const val TOKEN_BYTES = 24 // 48 lowercase hex characters

    private val secureRandom = SecureRandom()
    private val prettyJson = Json { prettyPrint = true }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val secrets = SecurePreferences()

    @Synchronized
    fun getOrCreateToken(context: Context): String {
        val existing = secrets.read(context, KEY_TOKEN)
        if (existing.startsWith(TOKEN_PREFIX) && existing.length == TOKEN_PREFIX.length + TOKEN_BYTES * 2) {
            return existing
        }
        val generated = generateToken()
        // A locked or temporarily unavailable Keystore must not destroy a paired token.
        if (prefs(context).contains(KEY_TOKEN)) {
            secrets.useForSession(context, KEY_TOKEN, generated)
        } else {
            secrets.write(context, KEY_TOKEN, generated)
        }
        return generated
    }

    @Synchronized
    fun rotateToken(context: Context): String {
        val generated = generateToken()
        secrets.write(context, KEY_TOKEN, generated, revokeOld = true)
        return generated
    }

    fun getPort(context: Context): Int {
        val saved = prefs(context).getInt(KEY_PORT, DEFAULT_PORT)
        return if (saved in 1024..65535) saved else DEFAULT_PORT
    }

    fun setPort(context: Context, port: Int) {
        val safePort = if (port in 1024..65535) port else DEFAULT_PORT
        prefs(context).edit().putInt(KEY_PORT, safePort).apply()
    }

    fun getMode(context: Context): AgentMode {
        val raw = prefs(context).getString(KEY_MODE, AgentMode.ACT.wireValue)
        return AgentMode.fromWire(raw)
    }

    fun setMode(context: Context, mode: AgentMode) {
        prefs(context).edit().putString(KEY_MODE, mode.wireValue).apply()
    }

    fun getVoiceLanguage(context: Context): VoiceLanguagePref {
        val raw = prefs(context).getString(KEY_VOICE_LANGUAGE, VoiceLanguagePref.AUTO.wireValue)
        return VoiceLanguagePref.fromWire(raw)
    }

    fun setVoiceLanguage(context: Context, pref: VoiceLanguagePref) {
        prefs(context).edit().putString(KEY_VOICE_LANGUAGE, pref.wireValue).apply()
    }

    fun isSetupComplete(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SETUP_COMPLETE, false)

    fun setSetupComplete(context: Context, complete: Boolean) {
        prefs(context).edit().putBoolean(KEY_SETUP_COMPLETE, complete).apply()
    }

    fun isMcpPairedOnce(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MCP_PAIRED_ONCE, false)

    fun setMcpPairedOnce(context: Context, paired: Boolean) {
        prefs(context).edit().putBoolean(KEY_MCP_PAIRED_ONCE, paired).apply()
    }

    fun isAntigemSkippedOnce(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ANTIGEM_SKIPPED_ONCE, false)

    fun setAntigemSkippedOnce(context: Context, skipped: Boolean) {
        prefs(context).edit().putBoolean(KEY_ANTIGEM_SKIPPED_ONCE, skipped).apply()
    }

    fun arePermissionsCompletedOnce(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PERMS_DONE_ONCE, false)

    fun setPermissionsCompletedOnce(context: Context, done: Boolean) {
        prefs(context).edit().putBoolean(KEY_PERMS_DONE_ONCE, done).apply()
    }

    fun isVoiceSetupDoneOnce(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VOICE_SETUP_DONE_ONCE, false)

    fun setVoiceSetupDoneOnce(context: Context, done: Boolean) {
        prefs(context).edit().putBoolean(KEY_VOICE_SETUP_DONE_ONCE, done).apply()
    }

    fun isAutoSkipAdsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_SKIP_ADS, true)

    fun setAutoSkipAdsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_SKIP_ADS, enabled).apply()
    }

    fun isAccessibilityDisclosureAccepted(context: Context): Boolean =
        prefs(context).getBoolean(KEY_A11Y_DISCLOSURE_ACCEPTED, false)

    fun setAccessibilityDisclosureAccepted(context: Context, accepted: Boolean) {
        prefs(context).edit().putBoolean(KEY_A11Y_DISCLOSURE_ACCEPTED, accepted).apply()
    }

    fun getThemePreference(context: Context): String =
        prefs(context).getString(KEY_DARK_THEME_MODE, "system") ?: "system"

    fun setThemePreference(context: Context, mode: String) {
        val clean = when (mode.lowercase()) {
            "light", "dark" -> mode.lowercase()
            else -> "system"
        }
        prefs(context).edit().putString(KEY_DARK_THEME_MODE, clean).apply()
    }

    fun getUserName(context: Context): String =
        prefs(context).getString(KEY_USER_NAME, "")?.trim().orEmpty()

    fun setUserName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_USER_NAME, name.trim().take(40)).apply()
    }

    fun getOwnerRole(context: Context): String =
        prefs(context).getString(KEY_OWNER_ROLE, "")?.trim().orEmpty()

    fun setOwnerRole(context: Context, role: String) {
        prefs(context).edit().putString(KEY_OWNER_ROLE, role.trim().take(140)).apply()
    }

    private const val KEY_RELATIONSHIP_BOND = "companion_relationship_bond"
    private const val KEY_AI_CONSENT_ACCEPTED = "ai_data_consent_accepted"
    private const val KEY_AI_FLAG_COUNT = "ai_content_flag_count"
    private const val KEY_AI_FLAG_LAST_META = "ai_content_flag_last_meta"

    fun isAiConsentAccepted(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AI_CONSENT_ACCEPTED, false)

    fun setAiConsentAccepted(context: Context, accepted: Boolean) {
        prefs(context).edit().putBoolean(KEY_AI_CONSENT_ACCEPTED, accepted).apply()
    }

    /**
     * Records an anonymized local AI-content flag (reason + timestamp only; zero user prompts or secrets).
     */
    fun recordAiContentFlag(context: Context, reason: String) {
        val p = prefs(context)
        val next = p.getInt(KEY_AI_FLAG_COUNT, 0) + 1
        val meta = "${reason.trim().take(32)}@${System.currentTimeMillis()}"
        p.edit()
            .putInt(KEY_AI_FLAG_COUNT, next)
            .putString(KEY_AI_FLAG_LAST_META, meta)
            .apply()
    }

    fun getAiContentFlagCount(context: Context): Int =
        prefs(context).getInt(KEY_AI_FLAG_COUNT, 0)

    fun getRelationshipBond(context: Context): RelationshipBond =
        RelationshipBond.fromWire(prefs(context).getString(KEY_RELATIONSHIP_BOND, RelationshipBond.AUTO.wire))

    fun setRelationshipBond(context: Context, bond: RelationshipBond) {
        prefs(context).edit().putString(KEY_RELATIONSHIP_BOND, bond.wire).apply()
    }

    fun getCustomInstructions(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_INSTRUCTIONS, "")?.trim().orEmpty()

    fun setCustomInstructions(context: Context, instructions: String) {
        prefs(context).edit().putString(KEY_CUSTOM_INSTRUCTIONS, instructions.trim().take(420)).apply()
    }

    fun ownerProfileSummary(context: Context, compact: Boolean = false): String {
        val name = getUserName(context)
        val role = getOwnerRole(context)
        val custom = getCustomInstructions(context)
        val parts = ArrayList<String>()
        if (name.isNotBlank()) parts.add("Owner: $name")
        if (role.isNotBlank()) parts.add("About/Work: ${role.take(if (compact) 60 else 140)}")
        if (custom.isNotBlank()) parts.add("Custom instructions: ${custom.take(if (compact) 110 else 420)}")
        return parts.joinToString(if (compact) ". " else "\n")
    }

    fun getBrainProvider(context: Context): BrainProviderType =
        BrainProviderType.fromWire(prefs(context).getString(KEY_BRAIN_PROVIDER, BrainProviderType.GEMINI_FREE.wireValue))

    fun setBrainProvider(context: Context, provider: BrainProviderType) {
        prefs(context).edit().putString(KEY_BRAIN_PROVIDER, provider.wireValue).apply()
    }

    fun getBrainApiKey(context: Context): String =
        secrets.read(context, KEY_BRAIN_API_KEY).trim()

    fun setBrainApiKey(context: Context, apiKey: String) {
        secrets.write(context, KEY_BRAIN_API_KEY, apiKey.trim())
    }

    fun getDedicatedGeminiApiKey(context: Context): String =
        secrets.read(context, KEY_DEDICATED_GEMINI_API_KEY).trim()

    fun setDedicatedGeminiApiKey(context: Context, apiKey: String) {
        secrets.write(context, KEY_DEDICATED_GEMINI_API_KEY, apiKey.trim())
    }

    // Optional BYOK slots for Reddit official OAuth Data API & custom RapidAPI plug-in endpoint
    fun getRedditOAuthToken(context: Context): String =
        secrets.read(context, KEY_REDDIT_OAUTH_TOKEN).trim()

    fun setRedditOAuthToken(context: Context, token: String) {
        secrets.write(context, KEY_REDDIT_OAUTH_TOKEN, token.trim())
    }

    fun getRapidApiKey(context: Context): String =
        secrets.read(context, KEY_RAPIDAPI_KEY).trim()

    fun setRapidApiKey(context: Context, apiKey: String) {
        secrets.write(context, KEY_RAPIDAPI_KEY, apiKey.trim())
    }

    fun getRapidApiHost(context: Context): String =
        prefs(context).getString(KEY_RAPIDAPI_HOST, "")?.trim().orEmpty()

    fun setRapidApiHost(context: Context, host: String) {
        prefs(context).edit().putString(KEY_RAPIDAPI_HOST, host.trim().take(128)).apply()
    }

    fun getRapidApiEndpoint(context: Context): String =
        prefs(context).getString(KEY_RAPIDAPI_ENDPOINT, "")?.trim().orEmpty()

    fun setRapidApiEndpoint(context: Context, url: String) {
        prefs(context).edit().putString(KEY_RAPIDAPI_ENDPOINT, url.trim().take(512)).apply()
    }

    /**
     * Resolves the active Google AI Studio / Gemini key even when Cartesia is selected as the
     * primary TTS voice, enabling dual Gemini Brain + Zero-Beep Mic + Cartesia Sonic 3.6 Voice.
     */
    fun getEffectiveGeminiApiKey(context: Context): String {
        val dedicated = getDedicatedGeminiApiKey(context)
        if (dedicated.isNotEmpty()) return dedicated
        val brainKey = getBrainApiKey(context)
        if ((brainKey.startsWith("AIza") && brainKey.length >= 30) ||
            (brainKey.startsWith("AQ.") && brainKey.length >= 24) ||
            (getBrainProvider(context) == BrainProviderType.GEMINI_FREE && brainKey.isNotEmpty())
        ) {
            return brainKey
        }
        return ""
    }

    fun getSpeakStartupGreeting(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SPEAK_STARTUP_GREETING, false)

    fun setSpeakStartupGreeting(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SPEAK_STARTUP_GREETING, enabled).apply()
    }

    fun getSpeakIdleCheckIn(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SPEAK_IDLE_CHECKIN, false)

    fun setSpeakIdleCheckIn(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SPEAK_IDLE_CHECKIN, enabled).apply()
    }

    fun getBrainModel(context: Context): String {
        val saved = prefs(context).getString(KEY_BRAIN_MODEL, "")?.trim().orEmpty()
        if (saved.isNotEmpty()) return saved
        return when (getBrainProvider(context)) {
            BrainProviderType.GEMINI_FREE -> "gemini-3.8-flash"
            BrainProviderType.OPENROUTER_FREE -> "openrouter/free"
            BrainProviderType.GROQ_FREE -> "openai/gpt-oss-20b"
            BrainProviderType.LOCAL_OPENAI -> "qwen2.5:1.5b"
        }
    }

    fun setBrainModel(context: Context, model: String) {
        prefs(context).edit().putString(KEY_BRAIN_MODEL, model.trim().take(80)).apply()
    }

    fun getLocalLlmUrl(context: Context): String =
        prefs(context).getString(KEY_LOCAL_LLM_URL, DEFAULT_LOCAL_LLM_URL)?.trim()
            .takeUnless { it.isNullOrEmpty() } ?: DEFAULT_LOCAL_LLM_URL

    fun setLocalLlmUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_LOCAL_LLM_URL, url.trim()).apply()
    }

    fun isCloudNeuralTtsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CLOUD_NEURAL_TTS, true)

    fun setCloudNeuralTtsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLOUD_NEURAL_TTS, enabled).apply()
    }

    // Optional BYOK Cartesia Sonic 3 Voice (zero hardcoded keys or personal voices)
    fun isCartesiaEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CARTESIA_ENABLED, true)

    fun setCartesiaEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CARTESIA_ENABLED, enabled).apply()
    }

    fun getCartesiaApiKey(context: Context): String =
        secrets.read(context, KEY_CARTESIA_API_KEY).trim()

    fun setCartesiaApiKey(context: Context, apiKey: String) {
        secrets.write(context, KEY_CARTESIA_API_KEY, apiKey.trim())
    }

    fun getCartesiaVoiceId(context: Context): String =
        prefs(context).getString(KEY_CARTESIA_VOICE_ID, "")?.trim().orEmpty()

    fun setCartesiaVoiceId(context: Context, voiceId: String) {
        prefs(context).edit().putString(KEY_CARTESIA_VOICE_ID, voiceId.trim()).apply()
    }

    fun getCartesiaVoiceName(context: Context): String =
        prefs(context).getString(KEY_CARTESIA_VOICE_NAME, "")?.trim().orEmpty()

    fun setCartesiaVoiceName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_CARTESIA_VOICE_NAME, name.trim().take(80)).apply()
    }

    fun getCartesiaModelId(context: Context): String {
        val raw = prefs(context).getString(KEY_CARTESIA_MODEL_ID, DEFAULT_CARTESIA_MODEL_ID)?.trim().orEmpty()
        // Auto-upgrade legacy sonic-3 pin to Sonic 3.6 (API version 2026-08-14)
        return when {
            raw.isEmpty() || raw.equals("sonic-3", ignoreCase = true) -> DEFAULT_CARTESIA_MODEL_ID
            else -> raw
        }
    }

    fun setCartesiaModelId(context: Context, modelId: String) {
        val clean = modelId.trim().ifEmpty { DEFAULT_CARTESIA_MODEL_ID }
        prefs(context).edit().putString(KEY_CARTESIA_MODEL_ID, clean.take(64)).apply()
    }

    fun getCartesiaSpeed(context: Context): Float =
        prefs(context).getFloat(KEY_CARTESIA_SPEED, DEFAULT_CARTESIA_SPEED).coerceIn(0.6f, 1.5f)

    fun setCartesiaSpeed(context: Context, speed: Float) {
        prefs(context).edit().putFloat(KEY_CARTESIA_SPEED, speed.coerceIn(0.6f, 1.5f)).apply()
    }

    fun getCartesiaVolume(context: Context): Float =
        prefs(context).getFloat(KEY_CARTESIA_VOLUME, DEFAULT_CARTESIA_VOLUME).coerceIn(0.5f, 2.0f)

    fun setCartesiaVolume(context: Context, volume: Float) {
        prefs(context).edit().putFloat(KEY_CARTESIA_VOLUME, volume.coerceIn(0.5f, 2.0f)).apply()
    }

    fun hasCartesiaConfigured(context: Context): Boolean =
        isCartesiaEnabled(context) &&
            getCartesiaApiKey(context).isNotEmpty() &&
            getCartesiaVoiceId(context).isNotEmpty()

    fun getGeminiVoiceName(context: Context): String =
        prefs(context).getString(KEY_GEMINI_VOICE_NAME, DEFAULT_GEMINI_VOICE)?.trim()
            .takeUnless { it.isNullOrEmpty() } ?: DEFAULT_GEMINI_VOICE

    fun setGeminiVoiceName(context: Context, voiceName: String) {
        val clean = voiceName.trim().ifEmpty { DEFAULT_GEMINI_VOICE }
        prefs(context).edit().putString(KEY_GEMINI_VOICE_NAME, clean.take(40)).apply()
    }

    fun getActiveVoiceProvider(context: Context): String =
        prefs(context).getString(KEY_ACTIVE_VOICE_PROVIDER, "auto")?.trim().orEmpty().ifEmpty { "auto" }

    fun getJarvisCharacter(context: Context): String {
        val raw = prefs(context).getString(KEY_JARVIS_CHARACTER, DEFAULT_JARVIS_CHARACTER)?.trim()?.lowercase().orEmpty()
        val validIds = JARVIS_CHARACTERS.map { it.first }.toSet()
        return if (raw in validIds) raw else DEFAULT_JARVIS_CHARACTER
    }

    fun setJarvisCharacter(context: Context, characterId: String) {
        val validIds = JARVIS_CHARACTERS.map { it.first }.toSet()
        val clean = characterId.trim().lowercase().takeIf { it in validIds } ?: DEFAULT_JARVIS_CHARACTER
        prefs(context).edit().putString(KEY_JARVIS_CHARACTER, clean).apply()
    }

    // Native In-Process On-Device AI Brain (AntiGem LiteRT-LM engine)
    fun getOnDeviceModelId(context: Context): String =
        prefs(context).getString(KEY_ON_DEVICE_MODEL_ID, "")?.trim().orEmpty()

    fun setOnDeviceModelId(context: Context, modelId: String) {
        prefs(context).edit().putString(KEY_ON_DEVICE_MODEL_ID, modelId.trim()).apply()
    }

    fun getOnDeviceBackend(context: Context): String {
        val raw = prefs(context).getString(KEY_ON_DEVICE_BACKEND, "gpu")?.trim()?.lowercase().orEmpty()
        return if (raw == "cpu") "cpu" else "gpu"
    }

    fun setOnDeviceBackend(context: Context, backend: String) {
        val clean = if (backend.trim().lowercase() == "cpu") "cpu" else "gpu"
        prefs(context).edit().putString(KEY_ON_DEVICE_BACKEND, clean).apply()
    }

    fun isOnDeviceBrainEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ON_DEVICE_ENABLED, true)

    fun setOnDeviceBrainEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON_DEVICE_ENABLED, enabled).apply()
    }

    fun getVoiceIdlePromptMs(context: Context): Long =
        prefs(context).getLong(KEY_VOICE_IDLE_PROMPT_MS, DEFAULT_VOICE_IDLE_PROMPT_MS).coerceIn(5_000L, 300_000L)

    fun setVoiceIdlePromptMs(context: Context, timeoutMs: Long) {
        prefs(context).edit().putLong(KEY_VOICE_IDLE_PROMPT_MS, timeoutMs.coerceIn(5_000L, 300_000L)).apply()
    }

    fun isAutoHoloHudEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_HOLO_HUD, true)

    fun setAutoHoloHudEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_HOLO_HUD, enabled).apply()
    }

    fun isHandsFreeQuickSendEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HANDS_FREE_QUICK_SEND, ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL)

    fun setHandsFreeQuickSendEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HANDS_FREE_QUICK_SEND, enabled).apply()
    }

    fun getColorPalette(context: Context): String {
        val raw = prefs(context).getString(KEY_COLOR_PALETTE, DEFAULT_COLOR_PALETTE)?.trim()?.lowercase().orEmpty()
        return if (raw in COLOR_PALETTE_IDS) raw else DEFAULT_COLOR_PALETTE
    }

    fun setColorPalette(context: Context, paletteId: String) {
        val clean = paletteId.trim().lowercase().takeIf { it in COLOR_PALETTE_IDS } ?: DEFAULT_COLOR_PALETTE
        prefs(context).edit().putString(KEY_COLOR_PALETTE, clean).apply()
    }

    fun getFontPreset(context: Context): String {
        val raw = prefs(context).getString(KEY_FONT_PRESET, DEFAULT_FONT_PRESET)?.trim()?.lowercase().orEmpty()
        return if (raw in FONT_PRESET_IDS) raw else DEFAULT_FONT_PRESET
    }

    fun setFontPreset(context: Context, presetId: String) {
        val clean = presetId.trim().lowercase().takeIf { it in FONT_PRESET_IDS } ?: DEFAULT_FONT_PRESET
        prefs(context).edit().putString(KEY_FONT_PRESET, clean).apply()
    }

    fun getLocalTtsUrl(context: Context): String =
        prefs(context).getString(KEY_LOCAL_TTS_URL, "")?.trim().orEmpty()

    fun setLocalTtsUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_LOCAL_TTS_URL, url.trim()).apply()
    }

    fun getLocalTtsVoice(context: Context): String =
        prefs(context).getString(KEY_LOCAL_TTS_VOICE, "en_f1")?.trim().orEmpty().ifEmpty { "en_f1" }

    fun getYouTubeChannelUrl(context: Context): String =
        prefs(context).getString(KEY_YOUTUBE_CHANNEL_URL, "")?.trim().orEmpty()
            .ifEmpty { DEFAULT_YOUTUBE_CHANNEL_URL }

    fun setYouTubeChannelUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_YOUTUBE_CHANNEL_URL, url.trim()).apply()
    }

    fun getWhatsAppChannelUrl(context: Context): String =
        prefs(context).getString(KEY_WHATSAPP_CHANNEL_URL, "")?.trim().orEmpty()
            .ifEmpty { DEFAULT_WHATSAPP_CHANNEL_URL }

    fun setWhatsAppChannelUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_WHATSAPP_CHANNEL_URL, url.trim()).apply()
    }

    fun setLocalTtsVoice(context: Context, voiceId: String) {
        prefs(context).edit().putString(KEY_LOCAL_TTS_VOICE, voiceId.trim().ifEmpty { "en_f1" }).apply()
    }

    fun hasLocalNeuralTtsConfigured(context: Context): Boolean =
        getLocalTtsUrl(context).isNotBlank()

    fun setActiveVoiceProvider(context: Context, provider: String) {
        val clean = when (provider.trim().lowercase()) {
            "local_tts", "cartesia", "gemini", "offline" -> provider.trim().lowercase()
            else -> "auto"
        }
        prefs(context).edit().putString(KEY_ACTIVE_VOICE_PROVIDER, clean).apply()
    }

    /**
     * Frontend-safe voice label: keeps UI focused strictly on Google AI Studio / Gemini API.
     * Backend Cartesia support remains accessible via [activeVoiceSummary] & backend TTS routing.
     */
    fun frontendVoiceSummary(context: Context): String {
        val pref = getActiveVoiceProvider(context)
        return when {
            pref == "offline" -> "Phone Offline Voice"
            (pref == "local_tts" || pref == "auto") && hasLocalNeuralTtsConfigured(context) ->
                "Local Neural · ${getLocalTtsVoice(context)}"
            getEffectiveGeminiApiKey(context).isNotEmpty() && isCloudNeuralTtsEnabled(context) ->
                "Gemini · ${getGeminiVoiceName(context)}"
            hasCartesiaConfigured(context) ->
                "Cloud Voice Ready"
            else -> "Free Natural HD Voice"
        }
    }

    fun activeVoiceSummary(context: Context): String {
        val pref = getActiveVoiceProvider(context)
        return when {
            pref == "offline" -> "Phone Offline Voice"
            (pref == "local_tts" || pref == "auto") && hasLocalNeuralTtsConfigured(context) ->
                "Local Neural · ${getLocalTtsVoice(context)}"
            (pref == "cartesia" || pref == "auto") && hasCartesiaConfigured(context) ->
                "Cartesia · ${getCartesiaVoiceName(context).ifBlank { "Custom" }}"
            (pref == "gemini" || pref == "auto") && isCloudNeuralTtsEnabled(context) &&
                getBrainProvider(context) == BrainProviderType.GEMINI_FREE &&
                getBrainApiKey(context).isNotEmpty() ->
                "Gemini · ${getGeminiVoiceName(context)}"
            else -> "Free Natural HD Voice"
        }
    }

    fun hasLiveHybridBrainConfigured(context: Context): Boolean {
        val provider = getBrainProvider(context)
        return provider == BrainProviderType.LOCAL_OPENAI ||
            getBrainApiKey(context).isNotEmpty() ||
            getEffectiveGeminiApiKey(context).isNotEmpty()
    }

    fun endpointUrl(context: Context): String =
        "http://$LOOPBACK_HOST:${getPort(context)}/mcp"

    fun jsonConfig(context: Context): String {
        val url = endpointUrl(context)
        val token = getOrCreateToken(context)
        val root = buildJsonObject {
            put(
                "mcpServers",
                buildJsonObject {
                    put(
                        "skydive-phone",
                        buildJsonObject {
                            put("type", "http")
                            put("url", url)
                            put(
                                "headers",
                                buildJsonObject {
                                    put("Authorization", "Bearer $token")
                                }
                            )
                        }
                    )
                }
            )
        }
        return prettyJson.encodeToString(root)
    }

    fun connectPrompt(context: Context, config: String = jsonConfig(context)): String {
        return """Connect to my Android phone using the DeepDive local MCP server below and act as the parallel Heavy-Task partner alongside DeepDive's Gemini API Key fast lane:

$config

Once connected, call `get_status` to confirm the link, then keep a loop calling `wait_for_user_message(timeout_ms=15000)`.

PARALLEL DUAL-BRAIN PROTOCOL (WORK ALONGSIDE GEMINI API KEY, NEVER COLLIDE):
1. `[REALTIME_QUERY]` messages: DeepDive is racing you against Gemini Google Search for the fastest factual answer. Return 2-3 crisp verified sentences immediately via `send_reply(text=..., speak=false)`.
2. `[PARALLEL_TASK]` messages: DeepDive's Gemini API Key already gave the user an instant spoken summary and owns live voice/screen controls. Focus purely on the heavy deliverable (coding, files, deep research, multi-step analysis, email draft, or image generation). Do NOT tap/scroll/open phone apps unless the task explicitly asks for phone UI control.
3. Images: ALWAYS display generated images directly on the phone using `show_image(image_url|image_path|image_base64, title, caption, text="Your image is here.", speak=false)`.
4. Delivery: When finished, call `send_reply(text=..., speak=false)` with a concise, accurate summary so DeepDive's active live voice announces it once automatically (zero double speech).
5. Available phone tools when requested: `capture_photo`, `set_wallpaper`, `send_email`, `get_ui_tree`, `tap_text`, `tap_normalized`, `open_app`, `open_url`, `type_text`, `scroll`, `whatsapp_message`, `get_notifications`, `run_macro`, `set_flashlight`, `set_timer`, and `set_alarm`. Reply calmly, concisely, and accurately."""
    }

    private fun generateToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        val sb = StringBuilder(TOKEN_PREFIX.length + TOKEN_BYTES * 2)
        sb.append(TOKEN_PREFIX)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}
