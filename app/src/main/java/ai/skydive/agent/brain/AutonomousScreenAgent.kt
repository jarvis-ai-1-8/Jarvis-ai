package ai.skydive.agent.brain

import android.content.Context
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.mcp.AntiGemSuperBridge
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.service.McpState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

data class AutonomousRunResult(
    val ok: Boolean,
    val stepsExecuted: Int,
    val summary: String
)

object AutonomousScreenAgent {

    private const val MAX_STEPS = 12
    private const val MAX_CONTINUOUS_STEPS = 48
    private const val MAX_CONSECUTIVE_NO_CHANGE = 4
    private val json = Json { ignoreUnknownKeys = true }


    suspend fun executeGoal(
        context: Context,
        backend: PhoneAgentBackend,
        goal: String,
        maxSteps: Int = MAX_STEPS
    ): AutonomousRunResult = withContext(Dispatchers.IO) {
        val svc = SkydiveAccessibilityService.instance
            ?: return@withContext AutonomousRunResult(false, 0, "Turn on Screen Control in Permissions first.")
        val initialTakeover = SkydiveAccessibilityService.takeoverEpoch()
        val deviceHeader = DeviceCornerAtlas.buildDeviceKnowledgeHeader(context)
        val isLongGoal = ContinuousTaskEngine.isLongTaskRequest(goal)
        val stepsLimit = if (isLongGoal) {
            maxOf(maxSteps, MAX_CONTINUOUS_STEPS).coerceIn(1, MAX_CONTINUOUS_STEPS)
        } else {
            maxSteps.coerceIn(1, MAX_STEPS)
        }
        val stepLog = ArrayList<String>(stepsLimit)
        var consecutiveNoChange = 0

        for (step in 1..stepsLimit) {
            if (ai.skydive.agent.core.JarvisPolicy.sleeping ||
                McpState.mode.value == AgentMode.PAUSE ||
                SkydiveAccessibilityService.takeoverEpoch() != initialTakeover) {
                return@withContext AutonomousRunResult(false, step - 1, "Stopped — you took back control.")
            }

            val tree = svc.captureUiTree(maxNodes = 65)
            if (ai.skydive.agent.core.JarvisPolicy.protected(context, tree.foregroundPackage)) {
                return@withContext AutonomousRunResult(false, step - 1, "Stopped on a protected private screen.")
            }
            val compactTree = svc.buildCompactTreeString(tree)
            val plannerPrompt = buildString {
                appendLine(deviceHeader)
                appendLine("GOAL: $goal")
                appendLine("STEP $step/$stepsLimit | PAST_STEPS: ${stepLog.takeLast(4).joinToString(" -> ").ifBlank { "none" }}")
                appendLine(SafetyFloorAndTaintGuard.sanitizeAndWrapUntrustedScreenText(compactTree, tree.foregroundPackage))
                appendLine(
                    """
Return STRICT JSON ONLY (no markdown):
{"action":"TAP_NODE|TAP_NORM|TAP_TEXT|TYPE|SCROLL|OPEN_APP|OPEN_SETTING|BACK|HOME|DONE","node_id":"#P1","x":500,"y":500,"text":"","label":"","reason":"short 4-word note"}
Rules:
- Prefer OPEN_SETTING (accessibility/wifi/hotspot/battery/display/etc.) or OPEN_APP over tapping through menus.
- Prefer TAP_NODE using the exact #P ID and accessible label from the current tree, or TAP_NORM (0..1000) for icon buttons.
- If the previous step had NO_CHANGE, try a different node, TAP_NORM, or SCROLL down.
- Emit DONE as soon as the goal is achieved.
                    """.trimIndent()
                )
            }

            val decisionJson = decideNextAction(context, plannerPrompt)
                ?: return@withContext AutonomousRunResult(false, step - 1, "Planner unavailable right now.")
            val action = decisionJson["action"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "DONE"
            val label = decisionJson["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val reason = decisionJson["reason"]?.jsonPrimitive?.contentOrNull.orEmpty()

            if (action == "DONE") {
                return@withContext AutonomousRunResult(true, step - 1, reason.ifBlank { "Completed: $goal" })
            }

            val beforePkg = tree.foregroundPackage
            val beforeCount = tree.nodes.size
            val res = when (action) {
                "OPEN_SETTING" -> {
                    val (ok, msg) = DeviceCornerAtlas.openSettingsCorner(
                        context,
                        decisionJson["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                    ok to msg
                }
                "OPEN_APP" -> {
                    val r = backend.call("open_app", buildJsonObject {
                        put("app", decisionJson["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    })
                    !r.isError to (r.payload["app"]?.jsonPrimitive?.contentOrNull ?: "Opened app")
                }
                "TAP_NODE" -> {
                    val nid = decisionJson["node_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val snap = tree.nodes.singleOrNull { it.id == nid }
                    if (snap == null || svc.resolveCachedNode(nid) != snap) {
                        return@withContext AutonomousRunResult(false, step - 1, "Target changed. Read the screen again.")
                    }
                    val r = backend.call("tap", buildJsonObject {
                        put("node_id", nid)
                        put("epoch_id", tree.epochId)
                        put("label", label.ifBlank { snap.label })
                    })
                    if (!r.isError) {
                        DeviceCornerAtlas.recordVerifiedLandmark(
                            context,
                            tree.foregroundPackage,
                            snap.label,
                            snap.viewIdResourceName,
                            (snap.normCenterX * 1000f).toInt(),
                            (snap.normCenterY * 1000f).toInt()
                        )
                    }
                    !r.isError to "tap($nid)"
                }
                "TAP_NORM" -> {
                    val x = decisionJson["x"]?.jsonPrimitive?.intOrNull ?: return@withContext AutonomousRunResult(false, step - 1, "Missing tap coordinate.")
                    val y = decisionJson["y"]?.jsonPrimitive?.intOrNull ?: return@withContext AutonomousRunResult(false, step - 1, "Missing tap coordinate.")
                    val r = backend.call("tap_normalized", buildJsonObject {
                        put("epoch_id", tree.epochId)
                        put("x_norm", x)
                        put("y_norm", y)
                        put("label", label)
                    })
                    !r.isError to "tap_norm($x,$y)"
                }
                "TAP_TEXT" -> {
                    val t = decisionJson["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val r = backend.call("tap_text", buildJsonObject { put("text", t); put("epoch_id", tree.epochId) })
                    !r.isError to "tap_text($t)"
                }
                "TYPE" -> {
                    val t = decisionJson["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val r = backend.call("type_text", buildJsonObject {
                        put("text", t)
                        put("submit", false)
                    })
                    !r.isError to "type($t)"
                }
                "SCROLL" -> {
                    val dir = decisionJson["text"]?.jsonPrimitive?.contentOrNull?.ifBlank { "down" } ?: "down"
                    val r = backend.call("scroll", buildJsonObject { put("direction", dir) })
                    !r.isError to "scroll($dir)"
                }
                "BACK" -> !backend.call("global_action", buildJsonObject { put("action", "back") }).isError to "back"
                "HOME" -> !backend.call("global_action", buildJsonObject { put("action", "home") }).isError to "home"
                else -> false to "unknown"
            }

            delay(360L)
            val afterTree = svc.captureUiTree(maxNodes = 65)
            val changed = afterTree.foregroundPackage != beforePkg || afterTree.nodes.size != beforeCount ||
                afterTree.nodes.take(6).map { it.label } != tree.nodes.take(6).map { it.label }
            stepLog.add("${res.second}:${if (!res.first) "FAIL" else if (changed) "OK" else "NO_CHANGE"}")
            if (res.first && changed) {
                consecutiveNoChange = 0
            } else {
                consecutiveNoChange++
                if (consecutiveNoChange >= MAX_CONSECUTIVE_NO_CHANGE) {
                    return@withContext AutonomousRunResult(
                        false,
                        step,
                        "Screen stopped responding after $step steps for: $goal"
                    )
                }
            }
        }
        AutonomousRunResult(true, stepsLimit, "Finished $stepsLimit steps for: $goal")
    }

    private suspend fun decideNextAction(context: Context, prompt: String): JsonObject? {
        // 1. Prefer live AntiGem SuperBridge if connected
        AntiGemSuperBridge.askAntiGem(
            context,
            "You are an expert Android UI navigator. Output strict JSON only.",
            prompt,
            timeoutMs = 8_000L
        )?.let { raw -> parseJsonObj(raw)?.let { return it } }

        // 2. Fallback to built-in Gemini-Helium / Gemini 3.8 Flash planner
        val apiKey = AgentPrefs.getEffectiveGeminiApiKey(context)
        if (apiKey.isEmpty()) return null
        val payload = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", prompt) })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.15)
                put("maxOutputTokens", 180)
                put("responseMimeType", "application/json")
            })
        }.toString()

        for (model in GeminiModelDiscovery.searchModels(apiKey)) {
            val res = runCatching {
                val conn = (URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 3_500
                    readTimeout = 9_000
                    setRequestProperty("x-goog-api-key", apiKey)
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                try {
                    conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
                    if (conn.responseCode !in 200..299) { GeminiModelDiscovery.httpError(conn.responseCode,model); return@runCatching null }
                    val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    val txt = json.parseToJsonElement(body).jsonObject["candidates"]?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                    parseJsonObj(txt)
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (res != null) return res
        }
        return null
    }

    private fun parseJsonObj(raw: String): JsonObject? {
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        return runCatching { json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject }.getOrNull()
    }
}
