package ai.skydive.agent.brain

import android.content.Context
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.service.McpState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.TimeZone

data class RealtimeSearchResult(
    val ok: Boolean,
    val source: String,
    val answer: String,
    val citations: List<String> = emptyList()
)

enum class DualBrainLane {
    FAST_API_ONLY,
    ANTIGEM_ONLY,
    PARALLEL_RACE,
    PARALLEL_SPLIT,
    LOCAL_OFFLINE
}

object RealtimeKnowledgeEngine {

    private val json = Json { ignoreUnknownKeys = true }

    // Blocking HTTP and MCP long polls cannot be joined on the voice response path.
    private val searches = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(6))
    internal suspend fun firstUsable(
        timeoutMs: Long,
        vararg lookups: suspend () -> RealtimeSearchResult?
    ): RealtimeSearchResult? {
        val replies = Channel<RealtimeSearchResult?>(lookups.size)
        val jobs = lookups.map { lookup ->
            searches.async {
                val result = try { lookup() } catch (_: Exception) { null }
                replies.trySend(result)
            }
        }
        return try {
            withTimeoutOrNull(timeoutMs) {
                repeat(lookups.size) {
                    val result = replies.receive()
                    if (result?.ok == true && result.answer.isNotBlank()) return@withTimeoutOrNull result
                }
                null
            }
        } finally {
            replies.close()
            jobs.forEach { it.cancel() }
        }
    }

    private val REALTIME_HINTS = listOf(
        "today", "now", "latest", "current", "live", "news", "weather", "temperature",
        "price", "rate", "score", "match", "won", "winner", "stock", "bitcoin", "gold",
        "dollar", "exchange", "election", "release", "update", "who is", "what is",
        "when is", "where is", "happened", "aaj", "abhi", "khabar", "mausam", "bhav",
        "आज", "अभी", "खबर", "मौसम", "ताजा", "ताज़ा", "कति", "नेपाल", "समाचार"
    )

    fun needsRealtimeWebSearch(query: String): Boolean {
        val low = query.trim().lowercase(Locale.US)
        if (low.length < 4) return false
        return REALTIME_HINTS.any { hint ->
            if (hint.first().code > 127) low.contains(hint)
            else Regex("(?<![a-z])" + Regex.escape(hint) + "(?![a-z])").containsMatchIn(low)
        }
    }

    /**
     * Pure planner choosing how to divide work between the fast Gemini API Key lane
     * and the heavy AntiGem MCP worker lane.
     */
    fun routeParallelLanes(
        query: String,
        hasApiKey: Boolean,
        hasAntiGem: Boolean,
        isHeavyTask: Boolean = false
    ): DualBrainLane = when {
        !hasApiKey && !hasAntiGem -> DualBrainLane.LOCAL_OFFLINE
        isHeavyTask && hasApiKey && hasAntiGem -> DualBrainLane.PARALLEL_SPLIT
        isHeavyTask && hasAntiGem -> DualBrainLane.ANTIGEM_ONLY
        isHeavyTask && hasApiKey -> DualBrainLane.FAST_API_ONLY
        hasApiKey && hasAntiGem && needsRealtimeWebSearch(query) -> DualBrainLane.PARALLEL_RACE
        hasApiKey -> DualBrainLane.FAST_API_ONLY
        else -> DualBrainLane.ANTIGEM_ONLY
    }

    /**
     * Fires Gemini API Key (Google Search Grounding) AND AntiGem MCP simultaneously in parallel
     * when both are available, returning the fastest verified answer immediately and cancelling
     * the slower lane to avoid duplicate work or delayed speech.
     */
    suspend fun searchRealtimeParallel(
        context: Context,
        query: String,
        apiKeyOverride: String = ""
    ): RealtimeSearchResult = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext RealtimeSearchResult(false, "none", "Empty query.")
        }
        val apiKey = apiKeyOverride.trim().ifBlank { AgentPrefs.getEffectiveGeminiApiKey(context) }
        val agState = ai.skydive.agent.mcp.AntiGemSuperBridge.currentLinkState(context)
        val antiGemLive = agState == ai.skydive.agent.mcp.AntiGemLinkState.LIVE_MCP ||
            agState == ai.skydive.agent.mcp.AntiGemLinkState.DIRECT_HTTP
        val agSource = if (agState == ai.skydive.agent.mcp.AntiGemLinkState.DIRECT_HTTP) "antigem_http" else "antigem_mcp"
        if (apiKey.isEmpty() || !antiGemLive) {
            return@withContext searchRealtime(
                context = context,
                query = cleanQuery,
                preferAntiGemFirst = antiGemLive && apiKey.isEmpty(),
                apiKeyOverride = apiKey
            )
        }

        val winner = firstUsable(8500L, {
            val payload = buildGoogleSearchGroundedRequest(cleanQuery,TimeZone.getDefault().id,LiveTemporalContext.todayIso())
            var hit: RealtimeSearchResult? = null
            for (model in GeminiModelDiscovery.groundedModels(apiKey)) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                hit = callGeminiGroundedOnce(model,apiKey,payload)
                if (hit != null) break
            }
            hit
        }, {
            val reply = ai.skydive.agent.mcp.AntiGemSuperBridge.askAntiGem(
                context, "Answer in two sentences with a supporting HTTPS source link.",
                "[REALTIME_QUERY] Search for current facts with a supporting HTTPS source link: $cleanQuery", 7500L)
            val urls = Regex("""https://[^\s<>]+""").findAll(reply.orEmpty()).map { it.value }.take(3).toList()
            if (reply.isNullOrBlank() || urls.isEmpty()) null else RealtimeSearchResult(true,agSource,reply.trim(),urls)
        })
        if (winner != null) return@withContext winner

        if (FastRoute.liveFact(cleanQuery) || LiveHeadlines.requested(cleanQuery))
            return@withContext RealtimeSearchResult(false, "unverified", "I couldn't verify a current result.")

        // Both online lanes failed -> free zero-key Wikipedia / DuckDuckGo fallback
        val wiki = runCatching {
            RichExplanationHub.fetchSummaryCardFast(
                cleanQuery,
                preferHindi = RichExplanationHub.containsDevanagari(cleanQuery)
            )
        }.getOrNull()
        if (wiki != null && wiki.spokenSummary.isNotBlank()) {
            return@withContext RealtimeSearchResult(
                true,
                "wikipedia",
                wiki.spokenSummary,
                listOfNotNull(wiki.sourceUrl.takeIf { it.isNotBlank() })
            )
        }
        val ddg = queryDuckDuckGoInstant(cleanQuery)
        if (!ddg.isNullOrBlank()) {
            return@withContext RealtimeSearchResult(true, "duckduckgo", ddg)
        }
        RealtimeSearchResult(false, "offline", "Could not reach live web search right now — check internet or API key.")
    }

    internal fun buildGoogleSearchGroundedRequest(query: String, timeZoneId: String, todayIso: String): String {
        val prompt = """
            Answer this real-time question accurately using live Google Search.
            Today: $todayIso | User Timezone: $timeZoneId
            Question: "$query"
            Rules:
            - Return 2 to 4 crisp, insightful, up-to-date sentences with real numbers/dates AND one sharp takeaway on why it matters.
            - Zero markdown bullets, zero asterisks, zero filler disclaimers.
            - Match the user's language (English, Hindi, Nepali, or Hinglish).
        """.trimIndent()
        return buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", prompt) })
                    })
                })
            })
            put("tools", buildJsonArray {
                add(buildJsonObject { put("google_search", JsonObject(emptyMap())) })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.45)
                put("maxOutputTokens", 560)
            })
        }.toString()
    }

    suspend fun searchRealtime(
        context: Context,
        query: String,
        preferAntiGemFirst: Boolean = false,
        apiKeyOverride: String = ""
    ): RealtimeSearchResult = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext RealtimeSearchResult(false, "none", "Empty query.")
        }

        val agState = ai.skydive.agent.mcp.AntiGemSuperBridge.currentLinkState(context)
        val antiGemLive = agState == ai.skydive.agent.mcp.AntiGemLinkState.LIVE_MCP ||
            agState == ai.skydive.agent.mcp.AntiGemLinkState.DIRECT_HTTP
        val agSource = if (agState == ai.skydive.agent.mcp.AntiGemLinkState.DIRECT_HTTP) "antigem_http" else "antigem_mcp"

        // 1. If AntiGem (MCP or Direct HTTP) is live AND caller wants AntiGem first, query AntiGem synchronously
        if (preferAntiGemFirst && antiGemLive) {
            val agReply = ai.skydive.agent.mcp.AntiGemSuperBridge.askAntiGem(
                context = context,
                systemPrompt = "Answer concisely with live up-to-date facts (2-4 crisp sentences, no markdown).",
                userTask = "[REALTIME_QUERY] Answer concisely with live up-to-date facts: $cleanQuery",
                timeoutMs = 12_000L
            )
            if (!agReply.isNullOrBlank()) {
                return@withContext RealtimeSearchResult(true, agSource, agReply.trim())
            }
        }

        // 2. Live Google Search Grounding via Gemini REST (standalone ~0.8-1.4s)
        val apiKey = apiKeyOverride.trim().ifBlank { AgentPrefs.getEffectiveGeminiApiKey(context) }
        if (apiKey.isNotEmpty()) {
            val payload = buildGoogleSearchGroundedRequest(
                query = cleanQuery,
                timeZoneId = TimeZone.getDefault().id,
                todayIso = LiveTemporalContext.todayIso()
            )
            for (model in GeminiModelDiscovery.groundedModels(apiKey)) {
                val grounded = callGeminiGroundedOnce(model, apiKey, payload)
                if (grounded != null) return@withContext grounded
            }
        }

        // 3. Secondary AntiGem (MCP or Direct HTTP) fallback if Gemini key is missing or rate-limited
        if (!preferAntiGemFirst && antiGemLive) {
            val agReply = ai.skydive.agent.mcp.AntiGemSuperBridge.askAntiGem(
                context = context,
                systemPrompt = "Search and answer concisely (2-4 crisp sentences, no markdown).",
                userTask = "[REALTIME_QUERY] Search and answer concisely: $cleanQuery",
                timeoutMs = 12_000L
            )
            if (!agReply.isNullOrBlank()) {
                return@withContext RealtimeSearchResult(true, agSource, agReply.trim())
            }
        }

        if (FastRoute.liveFact(cleanQuery) || LiveHeadlines.requested(cleanQuery))
            return@withContext RealtimeSearchResult(false, "unverified", "I couldn't verify a current result.")

        // 4. Free zero-key Wikipedia / DuckDuckGo fallback
        val wiki = runCatching {
            RichExplanationHub.fetchSummaryCardFast(
                cleanQuery,
                preferHindi = RichExplanationHub.containsDevanagari(cleanQuery)
            )
        }.getOrNull()
        if (wiki != null && wiki.spokenSummary.isNotBlank()) {
            return@withContext RealtimeSearchResult(
                true,
                "wikipedia",
                wiki.spokenSummary,
                listOfNotNull(wiki.sourceUrl.takeIf { it.isNotBlank() })
            )
        }
        val ddg = queryDuckDuckGoInstant(cleanQuery)
        if (!ddg.isNullOrBlank()) {
            return@withContext RealtimeSearchResult(true, "duckduckgo", ddg)
        }

        RealtimeSearchResult(false, "offline", "Could not reach live web search right now — check internet or API key.")
    }

    internal fun groundedFallback(question: String,key: String): RealtimeSearchResult? {
        if (key.isBlank()) return null
        val payload = buildGoogleSearchGroundedRequest(question,TimeZone.getDefault().id,LiveTemporalContext.todayIso())
        return GeminiModelDiscovery.groundedModels(key).firstNotNullOfOrNull { callGeminiGroundedOnce(it,key,payload) }
    }

    private fun callGeminiGroundedOnce(model: String, apiKey: String, payload: String): RealtimeSearchResult? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 2200
                readTimeout = 6500
                setRequestProperty("x-goog-api-key", apiKey)
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Connection", "keep-alive")
            }
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            if (conn.responseCode !in 200..299) {
                GeminiModelDiscovery.httpError(conn.responseCode,model)
                runCatching { conn.errorStream?.close() }
                conn.disconnect()
                return null
            }
            val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            conn.disconnect()
            val root = json.parseToJsonElement(body).jsonObject
            val cand = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
            val text = cand["content"]?.jsonObject?.get("parts")?.jsonArray
                ?.mapNotNull { if(it.jsonObject["thought"]?.jsonPrimitive?.contentOrNull=="true") null else it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                ?.joinToString("")?.trim().orEmpty()
            if (text.isBlank()) return null

            val sources = cand["groundingMetadata"]?.jsonObject?.get("groundingChunks")?.jsonArray
                ?.mapNotNull { it.jsonObject["web"]?.jsonObject?.get("uri")?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } }
                ?.distinct()?.take(3).orEmpty()

            if (sources.isEmpty()) return null
            GeminiModelDiscovery.groundedSuccess(apiKey,model)
            RealtimeSearchResult(true, "google_search:$model", text, sources)
        } catch (_: Throwable) {
            runCatching { conn?.disconnect() }
            null
        }
    }

    private fun queryDuckDuckGoInstant(query: String): String? = runCatching {
        val enc = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val conn = (URL("https://api.duckduckgo.com/?q=$enc&format=json&no_html=1&skip_disambig=1").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3_000
            readTimeout = 4_500
            setRequestProperty("User-Agent", "JARVIS-AI/4.7 (Android)")
        }
        if (conn.responseCode !in 200..299) {
            conn.disconnect()
            return null
        }
        val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        conn.disconnect()
        val obj = json.parseToJsonElement(body).jsonObject
        obj["AbstractText"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj["Answer"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
