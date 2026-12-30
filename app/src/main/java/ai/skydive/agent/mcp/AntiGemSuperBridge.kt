package ai.skydive.agent.mcp

import android.content.Context
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.service.McpState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

enum class AntiGemLinkState(val badge: String) {
    LIVE_MCP("AntiGem Live (MCP)"),
    DIRECT_HTTP("AntiGem Direct HTTP"),
    PAIRED_LISTENER_IDLE("AntiGem Paired · Start Listener"),
    STANDALONE_CLOUD("Built-In Cloud Brain")
}

object AntiGemSuperBridge {

    private const val PREF_ANTIGEM_DIRECT_URL = "antigem_direct_http_url"
    private val json = Json { ignoreUnknownKeys = true }

    fun getDirectHttpUrl(context: Context): String =
        context.applicationContext.getSharedPreferences("skydive_agent_prefs", Context.MODE_PRIVATE)
            .getString(PREF_ANTIGEM_DIRECT_URL, "")?.trim().orEmpty()

    fun setDirectHttpUrl(context: Context, url: String) {
        context.applicationContext.getSharedPreferences("skydive_agent_prefs", Context.MODE_PRIVATE)
            .edit().putString(PREF_ANTIGEM_DIRECT_URL, url.trim()).apply()
    }

    // Port 8789 belongs to this app's MCP server. A listening port alone does not
    // imply a desktop worker. Require an outstanding poll or a recent poll renewal.
    fun listenerReady(): Boolean = McpState.isAgentActivelyListening() &&
        (McpState.activeListenerCount.value > 0 ||
            System.currentTimeMillis()-McpState.lastPolledAtMs.value in 0L..2500L)

    fun currentLinkState(context: Context): AntiGemLinkState {
        val url = getDirectHttpUrl(context)
        return when {
            listenerReady() -> AntiGemLinkState.LIVE_MCP
            url.startsWith("http://") || url.startsWith("https://") -> AntiGemLinkState.DIRECT_HTTP
            McpState.agentConnected.value -> AntiGemLinkState.PAIRED_LISTENER_IDLE
            else -> AntiGemLinkState.STANDALONE_CLOUD
        }
    }

    /**
     * Queries AntiGem for planning or live answers via:
     * 1) Active MCP long-poll listener (`antigem_live_listener.py` on phone Linux or PC ADB)
     * 2) Direct OpenAI-compatible AntiGem HTTP endpoint (`http://127.0.0.1:8765`, `localhost`, or `https://...`)
     */
    suspend fun askAntiGem(
        context: Context,
        systemPrompt: String,
        userTask: String,
        timeoutMs: Long = 14_000L
    ): String? = withContext(Dispatchers.IO) {
        if (listenerReady()) {
            val mcpReply = McpState.enqueueAndAwaitReply(userTask, source = "deepdive_brain", timeoutMs = timeoutMs)
            if (!mcpReply.isNullOrBlank()) return@withContext mcpReply.trim()
        }

        val directUrl = getDirectHttpUrl(context)
        if (directUrl.startsWith("http://") || directUrl.startsWith("https://")) {
            val endpoint = if (directUrl.endsWith("/chat/completions")) directUrl else "${directUrl.trimEnd('/')}/v1/chat/completions"
            val payload = buildJsonObject {
                put("model", AgentPrefs.getBrainModel(context).ifBlank { "auto" })
                put("stream", false)
                put("max_tokens", 500)
                put("messages", buildJsonArray {
                    if (systemPrompt.isNotBlank()) {
                        add(buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        })
                    }
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", userTask)
                    })
                })
            }.toString()
            val directReply = runCatching {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 750
                    readTimeout = timeoutMs.toInt().coerceIn(3_000, 20_000)
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                try {
                    conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
                    if (conn.responseCode !in 200..299) { McpState.appendLog("AntiGem HTTP "+conn.responseCode); return@runCatching null }
                    val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    json.parseToJsonElement(body).jsonObject["choices"]?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull?.trim()
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (!directReply.isNullOrBlank()) return@withContext directReply
        }
        null
    }
}
