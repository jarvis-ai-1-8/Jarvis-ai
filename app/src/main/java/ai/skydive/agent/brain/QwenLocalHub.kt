package ai.skydive.agent.brain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Fast On-Device Qwen Auto-Discovery & Dual-Tier Brain Router.
 *
 * Keeps the APK lean (~20 MB) by detecting any local Qwen server running on-device or over
 * ADB loopback (Termux Ollama on :11434 or llama.cpp / PocketPal server on :8080):
 *   - Tier 1 (Fast Local Qwen): quick chat, everyday commands, short follow-ups (<300ms, $0)
 *   - Tier 2 (Deep Agent): biographies, rich visual explanations, news reads, multi-step apps
 */
object QwenLocalHub {

    const val OLLAMA_BASE = "http://127.0.0.1:11434"
    const val OLLAMA_CHAT_URL = "http://127.0.0.1:11434/v1/chat/completions"
    const val LLAMA_CPP_BASE = "http://127.0.0.1:8080"
    const val LLAMA_CPP_CHAT_URL = "http://127.0.0.1:8080/v1/chat/completions"

    const val TERMUX_QWEN_FAST_CMD =
        "pkg update -y && pkg install -y ollama && (ollama serve &) && sleep 2 && ollama pull qwen2.5:0.5b"
    const val TERMUX_QWEN_BALANCED_CMD =
        "pkg update -y && pkg install -y ollama && (ollama serve &) && sleep 2 && ollama pull qwen2.5:1.5b"

    private const val PROBE_TIMEOUT_MS = 90
    private const val ONLINE_CACHE_TTL_MS = 20_000L
    private const val OFFLINE_CACHE_TTL_MS = 60_000L

    private val json = Json { ignoreUnknownKeys = true }
    private val lastProbeMs = AtomicLong(0L)
    private val probeInFlight = AtomicBoolean(false)
    private val cachedStatus = AtomicReference(LocalQwenStatus.OFFLINE)

    data class LocalQwenStatus(
        val online: Boolean,
        val endpointUrl: String,
        val modelName: String,
        val serverKind: String
    ) {
        companion object {
            val OFFLINE = LocalQwenStatus(
                online = false,
                endpointUrl = OLLAMA_CHAT_URL,
                modelName = "qwen2.5:1.5b",
                serverKind = "offline"
            )
        }
    }

    private val MODEL_PRIORITY = listOf(
        "qwen2.5:0.5b", "qwen3:0.6b", "gemma3:1b", "qwen2.5:1.5b", "qwen3:1.7b",
        "gemma2:2b", "qwen2.5:3b", "qwen3:4b", "qwen2:1.5b", "qwen2:0.5b"
    )

    private val DEEP_TASK_MARKERS = listOf(
        "who is ", "who was ", "who are ", "tell me about ", "biography",
        "history of ", "in detail", "deep dive", "full explanation",
        "explain ", "compare ", "difference between ", "why does ",
        "how does ", "how do ", "teach me ", "what is ", "what are ",
        "with images", "with photos", "practical", "latest news",
        "recent posts", "trending", "step by step",
        "कौन है", "कौन थे", "के बारे में", "विस्तार से", "कैसे काम करता",
        "समझाओ", "क्या है", "इतिहास"
    )

    fun isDeepTaskQuery(query: String): Boolean {
        val norm = query.trim().lowercase(Locale.US)
        if (norm.isEmpty()) return false
        if (DEEP_TASK_MARKERS.any { norm.contains(it) }) return true
        return norm.split(Regex("\\s+")).size >= 14
    }

    fun pickFastestQwenModel(availableModels: List<String>): String? {
        if (availableModels.isEmpty()) return null
        val lowerMap = availableModels.associateBy { it.lowercase(Locale.US) }
        for (preferred in MODEL_PRIORITY) {
            lowerMap[preferred]?.let { return it }
            availableModels.firstOrNull { it.lowercase(Locale.US).startsWith(preferred) }?.let { return it }
        }
        availableModels.firstOrNull {
            val l = it.lowercase(Locale.US)
            l.contains("qwen") || l.contains("gemma")
        }?.let { return it }
        return availableModels.first()
    }

    fun describeActiveBrain(
        context: android.content.Context,
        antiGemLive: Boolean
    ): String {
        when (val status = LocalModelManager.readinessStatus(context)) {
            is OnDeviceReadiness.Ready -> {
                val hw = OnDeviceLiteRtBrain.state.value.activeBackend
                    ?: ai.skydive.agent.core.AgentPrefs.getOnDeviceBackend(context)
                return "${status.spec.displayName} · On-Device ${hw.uppercase(Locale.US)}"
            }
            is OnDeviceReadiness.MissingRuntime -> {
                return "Install engine for ${status.downloadedSpec.displayName}"
            }
            OnDeviceReadiness.MissingModel, OnDeviceReadiness.Disabled -> Unit
        }
        val local = cachedStatus.get()
        if (local.online) {
            val friendly = when {
                local.modelName.contains("gemma", ignoreCase = true) -> "Gemma (${local.modelName})"
                local.modelName.contains("qwen", ignoreCase = true) -> "Qwen (${local.modelName})"
                else -> local.modelName
            }
            return "$friendly · on-device"
        }
        if (ai.skydive.agent.core.AgentPrefs.hasLiveHybridBrainConfigured(context)) {
            val prov = ai.skydive.agent.core.AgentPrefs.getBrainProvider(context)
            val model = ai.skydive.agent.core.AgentPrefs.getBrainModel(context)
            return when (prov) {
                ai.skydive.agent.core.BrainProviderType.GEMINI_FREE -> "Gemini ($model)"
                ai.skydive.agent.core.BrainProviderType.OPENROUTER_FREE -> "OpenRouter ($model)"
                ai.skydive.agent.core.BrainProviderType.GROQ_FREE -> "Groq ($model)"
                ai.skydive.agent.core.BrainProviderType.LOCAL_OPENAI -> "Local ($model)"
            }
        }
        return if (antiGemLive) "AntiGem MCP Brain" else "Fast Reflex · tap to add Qwen"
    }

    fun friendlySetupHint(
        context: android.content.Context,
        hindi: Boolean = false
    ): String {
        val lastErr = OnDeviceLiteRtBrain.state.value.error
        return when (val st = LocalModelManager.readinessStatus(context)) {
            is OnDeviceReadiness.Ready -> {
                if (!lastErr.isNullOrBlank()) {
                    if (hindi) "${st.spec.displayName} लोड नहीं हो पाया: $lastErr"
                    else "${st.spec.displayName} hit an error: $lastErr"
                } else {
                    if (hindi) "${st.spec.displayName} तैयार नहीं हुआ — Settings में CPU मोड ट्राई करें।"
                    else "${st.spec.displayName} didn't reply — try switching GPU to CPU in Settings → On-Device AI."
                }
            }
            is OnDeviceReadiness.MissingRuntime -> {
                if (hindi) "${st.downloadedSpec.displayName} डाउनलोड हो चुका है — चालू करने के लिए Settings → On-Device AI में Install दबाएँ।"
                else "${st.downloadedSpec.displayName} is already downloaded — tap Install in Settings → On-Device AI to turn it on."
            }
            OnDeviceReadiness.Disabled -> {
                if (hindi) "Settings → On-Device AI में ऑन-डिवाइस Qwen/Gemma चालू करें।"
                else "Turn on the local model in Settings → On-Device AI (or add a Gemini key)."
            }
            OnDeviceReadiness.MissingModel -> {
                if (hindi) "लाइव जवाब के लिए Settings में Google AI Studio की जोड़ें।"
                else "Add a Google AI Studio key in Settings for live AI answers."
            }
        }
    }

    fun parseOllamaTagsJson(body: String): List<String> = runCatching {
        val arr = json.parseToJsonElement(body).jsonObject["models"]?.jsonArray ?: return emptyList()
        arr.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    fun parseOpenAiModelsJson(body: String): List<String> = runCatching {
        val arr = json.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: return emptyList()
        arr.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    fun cachedStatus(): LocalQwenStatus = cachedStatus.get()

    /**
     * Non-blocking background refresh so hot voice/command routing NEVER blocks on localhost TCP timeouts!
     */
    fun triggerBackgroundProbeIfStale(): LocalQwenStatus {
        val cur = cachedStatus.get()
        val now = System.currentTimeMillis()
        val ttl = if (cur.online) ONLINE_CACHE_TTL_MS else OFFLINE_CACHE_TTL_MS
        if ((now - lastProbeMs.get()) >= ttl && probeInFlight.compareAndSet(false, true)) {
            Thread({
                try {
                    probeLocalQwen(force = true)
                } finally {
                    probeInFlight.set(false)
                }
            }, "QwenBgProbe").apply {
                isDaemon = true
                start()
            }
        }
        return cur
    }

    fun probeLocalQwen(force: Boolean = false): LocalQwenStatus {
        val now = System.currentTimeMillis()
        val ttl = if (cachedStatus.get().online) ONLINE_CACHE_TTL_MS else OFFLINE_CACHE_TTL_MS
        if (!force && (now - lastProbeMs.get()) < ttl) {
            return cachedStatus.get()
        }
        lastProbeMs.set(now)

        val ollamaBody = httpGetFast("$OLLAMA_BASE/api/tags")
        if (ollamaBody != null) {
            val models = parseOllamaTagsJson(ollamaBody)
            val chosen = pickFastestQwenModel(models)
            if (!chosen.isNullOrBlank()) {
                val st = LocalQwenStatus(
                    online = true,
                    endpointUrl = OLLAMA_CHAT_URL,
                    modelName = chosen,
                    serverKind = "Ollama"
                )
                cachedStatus.set(st)
                return st
            }
        }

        val llamaBody = httpGetFast("$LLAMA_CPP_BASE/v1/models")
        if (llamaBody != null) {
            val models = parseOpenAiModelsJson(llamaBody)
            val chosen = pickFastestQwenModel(models) ?: "qwen2.5"
            val st = LocalQwenStatus(
                online = true,
                endpointUrl = LLAMA_CPP_CHAT_URL,
                modelName = chosen,
                serverKind = "llama.cpp"
            )
            cachedStatus.set(st)
            return st
        }

        cachedStatus.set(LocalQwenStatus.OFFLINE)
        return LocalQwenStatus.OFFLINE
    }

    private fun httpGetFast(urlStr: String): String? = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = PROBE_TIMEOUT_MS
            readTimeout = PROBE_TIMEOUT_MS
        }
        val code = conn.responseCode
        val body = if (code in 200..299) {
            conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        } else null
        conn.disconnect()
        body
    }.getOrNull()
}
