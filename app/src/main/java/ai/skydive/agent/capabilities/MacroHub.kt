package ai.skydive.agent.capabilities

import android.content.Context
import ai.skydive.agent.core.ActivityJournal
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.mcp.McpBackend
import ai.skydive.agent.service.McpState
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID

@Serializable
data class MacroStep(
    val tool: String,
    val args: JsonObject = JsonObject(emptyMap()),
    val label: String = ""
)

@Serializable
data class SkydiveMacro(
    val id: String,
    val name: String,
    val description: String,
    val triggers: List<String> = emptyList(),
    val steps: List<MacroStep>,
    val builtIn: Boolean = false
)

data class MacroRunResult(
    val ok: Boolean,
    val macroName: String,
    val completedSteps: Int,
    val totalSteps: Int,
    val durationMs: Long,
    val detail: String
)

/**
 * On-Device Macro & Routine Studio:
 * - Pre-loaded with practical 1-tap & voice-triggered routines (Focus Mode, Cinema Mode,
 *   Night Wind-Down, Clean Desk).
 * - Users or AntiGem MCP can save, list, trigger, and delete custom multi-step routines
 *   that execute locally in milliseconds at $0 cost.
 */
object MacroHub {

    private const val PREFS_MACROS = "skydive_macros_prefs"
    private const val KEY_CUSTOM_MACROS = "custom_macros_json"
    private const val MAX_CUSTOM_MACROS = 40
    private const val MAX_STEPS_PER_MACRO = 15

    private val SAFE_MACRO_TOOLS = setOf(
        "open_app", "youtube_search", "play_music", "media_control",
        "set_volume", "set_brightness", "set_dnd", "set_auto_rotate",
        "set_flashlight", "set_auto_skip_ads", "skip_ad", "open_system_panel",
        "global_action", "window_control", "scroll", "auto_scroll", "reels_autoscroll",
        "tap_text", "tap", "swipe", "type_text", "paste_text", "set_clipboard", "open_url",
        "set_timer", "set_alarm", "clear_overlay", "wait_ms"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val BUILT_IN_MACROS: List<SkydiveMacro> = listOf(
        SkydiveMacro(
            id = "builtin_focus",
            name = "Focus Mode",
            description = "DND on · Volume 15% · Brightness 45% · Clean Home screen",
            triggers = listOf("focus mode", "deep work", "study mode", "फोकस मोड"),
            steps = listOf(
                MacroStep("set_dnd", buildJsonObject { put("enabled", true) }, "Enable DND"),
                MacroStep("set_volume", buildJsonObject { put("stream", "media"); put("level", 15) }, "Volume 15%"),
                MacroStep("set_brightness", buildJsonObject { put("level", 45) }, "Brightness 45%"),
                MacroStep("global_action", buildJsonObject { put("action", "home") }, "Go Home")
            ),
            builtIn = true
        ),
        SkydiveMacro(
            id = "builtin_cinema",
            name = "Cinema Mode",
            description = "Auto-skip ads ON · Volume 75% · Brightness 85% · Open YouTube",
            triggers = listOf("cinema mode", "movie mode", "watch mode", "सिनेमा मोड"),
            steps = listOf(
                MacroStep("set_auto_skip_ads", buildJsonObject { put("enabled", true) }, "Auto-Skip Ads ON"),
                MacroStep("set_volume", buildJsonObject { put("stream", "media"); put("level", 75) }, "Volume 75%"),
                MacroStep("set_brightness", buildJsonObject { put("level", 85) }, "Brightness 85%"),
                MacroStep("open_app", buildJsonObject { put("app", "YouTube") }, "Launch YouTube")
            ),
            builtIn = true
        ),
        SkydiveMacro(
            id = "builtin_night",
            name = "Night Wind-Down",
            description = "Flashlight off · Brightness 12% · Volume 10% · DND on",
            triggers = listOf("night mode", "sleep mode", "bedtime mode", "good night routine", "नाइट मोड"),
            steps = listOf(
                MacroStep("set_flashlight", buildJsonObject { put("enabled", false) }, "Torch Off"),
                MacroStep("set_volume", buildJsonObject { put("stream", "media"); put("level", 10) }, "Volume 10%"),
                MacroStep("set_brightness", buildJsonObject { put("level", 12) }, "Brightness 12%"),
                MacroStep("set_dnd", buildJsonObject { put("enabled", true) }, "Enable DND")
            ),
            builtIn = true
        ),
        SkydiveMacro(
            id = "builtin_reels_handsfree",
            name = "Reels Hands-Free",
            description = "Volume 60% · Auto-skip ads ON · Start Instagram Reels Pilot",
            triggers = listOf("reels mode", "reels hands free", "start reels", "रील्स मोड"),
            steps = listOf(
                MacroStep("set_auto_skip_ads", buildJsonObject { put("enabled", true) }, "Auto-Skip Ads ON"),
                MacroStep("set_volume", buildJsonObject { put("stream", "media"); put("level", 60) }, "Volume 60%"),
                MacroStep("reels_autoscroll", buildJsonObject { put("enable", true); put("app_name", "instagram") }, "Start Reels Pilot")
            ),
            builtIn = true
        ),
        SkydiveMacro(
            id = "builtin_morning_brief",
            name = "Morning Commute",
            description = "Brightness 80% · Volume 70% · DND off · Play Music",
            triggers = listOf("morning mode", "commute mode", "morning routine", "मॉर्निंग मोड"),
            steps = listOf(
                MacroStep("set_dnd", buildJsonObject { put("enabled", false) }, "Disable DND"),
                MacroStep("set_brightness", buildJsonObject { put("level", 80) }, "Brightness 80%"),
                MacroStep("set_volume", buildJsonObject { put("stream", "media"); put("level", 70) }, "Volume 70%"),
                MacroStep("play_music", JsonObject(emptyMap()), "Start Music")
            ),
            builtIn = true
        ),
        SkydiveMacro(
            id = "builtin_clean_desk",
            name = "Clean Desk",
            description = "Clear overlays · Close current app window · Return Home",
            triggers = listOf("clean desk", "clear workspace", "close everything", "क्लीन डेस्क"),
            steps = listOf(
                MacroStep("clear_overlay", JsonObject(emptyMap()), "Clear overlays"),
                MacroStep("window_control", buildJsonObject { put("action", "close_window") }, "Close active window"),
                MacroStep("global_action", buildJsonObject { put("action", "home") }, "Return Home")
            ),
            builtIn = true
        )
    )

    fun listMacros(context: Context): List<SkydiveMacro> =
        BUILT_IN_MACROS + loadCustomMacros(context)

    fun findMacro(context: Context, idOrQuery: String): SkydiveMacro? {
        val needle = idOrQuery.trim().lowercase(Locale.US)
            .removePrefix("run ")
            .removePrefix("start ")
            .removePrefix("execute ")
            .removePrefix("macro ")
            .removePrefix("routine ")
            .removeSuffix(" macro")
            .removeSuffix(" routine")
            .removeSuffix(" chalu karo")
            .removeSuffix(" चलाओ")
            .trim()
        if (needle.isEmpty()) return null

        val all = listMacros(context)
        return all.firstOrNull { it.id.equals(needle, ignoreCase = true) }
            ?: all.firstOrNull { it.name.equals(needle, ignoreCase = true) }
            ?: all.firstOrNull { m -> m.triggers.any { t -> t.equals(needle, ignoreCase = true) } }
            ?: all.firstOrNull { m ->
                m.name.lowercase(Locale.US).contains(needle) ||
                    m.triggers.any { t -> needle.contains(t.lowercase(Locale.US)) }
            }
    }

    @Synchronized
    fun saveMacro(
        context: Context,
        name: String,
        description: String,
        triggers: List<String>,
        steps: List<MacroStep>,
        existingId: String? = null
    ): SkydiveMacro {
        val cleanName = name.trim().take(48)
        require(cleanName.isNotEmpty()) { "Please give your macro a short name." }
        require(steps.isNotEmpty()) { "A macro needs at least 1 action step." }
        require(steps.size <= MAX_STEPS_PER_MACRO) { "Macros support up to $MAX_STEPS_PER_MACRO steps." }

        for ((idx, s) in steps.withIndex()) {
            require(s.tool in SAFE_MACRO_TOOLS) {
                "Step ${idx + 1} uses '${s.tool}', which isn't permitted inside an automated macro."
            }
        }

        val current = loadCustomMacros(context).toMutableList()
        val resolvedId = existingId?.takeIf { it.isNotBlank() && !it.startsWith("builtin_") }
            ?: current.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }?.id
            ?: "macro_${UUID.randomUUID().toString().take(8)}"

        val cleanTriggers = (triggers.map { it.trim().lowercase(Locale.US) } + cleanName.lowercase(Locale.US))
            .filter { it.isNotEmpty() }
            .distinct()
            .take(8)

        val macro = SkydiveMacro(
            id = resolvedId,
            name = cleanName,
            description = description.trim().ifBlank { "${steps.size} automated steps" }.take(120),
            triggers = cleanTriggers,
            steps = steps,
            builtIn = false
        )

        val idx = current.indexOfFirst { it.id == resolvedId }
        if (idx >= 0) {
            current[idx] = macro
        } else {
            if (current.size >= MAX_CUSTOM_MACROS) {
                current.removeAt(0)
            }
            current.add(macro)
        }
        persistCustomMacros(context, current)
        return macro
    }

    @Synchronized
    fun deleteMacro(context: Context, idOrName: String): Boolean {
        val needle = idOrName.trim()
        if (needle.isEmpty()) return false
        val current = loadCustomMacros(context).toMutableList()
        val removed = current.removeAll {
            it.id.equals(needle, ignoreCase = true) || it.name.equals(needle, ignoreCase = true)
        }
        if (removed) {
            persistCustomMacros(context, current)
        }
        return removed
    }

    fun runMacro(context: Context, backend: McpBackend, idOrQuery: String): MacroRunResult {
        if (McpState.mode.value == AgentMode.PAUSE) {
            return MacroRunResult(
                ok = false,
                macroName = idOrQuery,
                completedSteps = 0,
                totalSteps = 0,
                durationMs = 0L,
                detail = "JARVIS AI is paused — switch to Act mode to run macros."
            )
        }

        val macro = findMacro(context, idOrQuery)
            ?: return MacroRunResult(
                ok = false,
                macroName = idOrQuery,
                completedSteps = 0,
                totalSteps = 0,
                durationMs = 0L,
                detail = "Couldn't find a macro matching \"$idOrQuery\"."
            )

        val startedNs = System.nanoTime()
        var completed = 0
        var lastNote = ""

        McpState.setCaption("Running ${macro.name}…")
        McpState.appendLog("Macro start: ${macro.name} (${macro.steps.size} steps)")

        for (step in macro.steps) {
            if (McpState.mode.value == AgentMode.PAUSE) {
                break
            }
            if (step.tool == "wait_ms") {
                var rem = step.args["ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.coerceIn(50L, 4000L) ?: 300L
                var pausedMidWait = false
                while (rem > 0L) {
                    if (McpState.mode.value == AgentMode.PAUSE) {
                        pausedMidWait = true
                        break
                    }
                    val slice = minOf(rem, 80L)
                    runCatching { Thread.sleep(slice) }
                    rem -= slice
                }
                if (pausedMidWait) break
                completed++
                continue
            }
            val res = backend.call(step.tool, step.args)
            if (!res.isError) {
                completed++
                res.payload["detail"]?.jsonPrimitive?.contentOrNull?.let { lastNote = it }
            } else {
                // Soft-continue across non-fatal permission steps (like DND/WriteSettings not yet granted)
                val err = res.payload["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
                lastNote = err
            }
        }

        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
        val ok = completed > 0
        val summary = if (completed == macro.steps.size) {
            "Completed ${macro.name} (${completed}/${macro.steps.size} steps)."
        } else if (completed > 0) {
            "Ran ${macro.name} ($completed/${macro.steps.size} steps" +
                (if (lastNote.isNotBlank()) " — $lastNote" else "") + ")."
        } else {
            "Couldn't run ${macro.name}" + (if (lastNote.isNotBlank()) ": $lastNote" else ".")
        }

        ActivityJournal.record(context, "macro", "Ran macro: ${macro.name}")
        McpState.setCaption(summary)
        McpState.appendLog("Macro done: $summary (${elapsedMs}ms)")
        return MacroRunResult(
            ok = ok,
            macroName = macro.name,
            completedSteps = completed,
            totalSteps = macro.steps.size,
            durationMs = elapsedMs,
            detail = summary
        )
    }

    private fun loadCustomMacros(context: Context): List<SkydiveMacro> {
        val sp = context.applicationContext.getSharedPreferences(PREFS_MACROS, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_CUSTOM_MACROS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<SkydiveMacro>>(raw)
        }.getOrDefault(emptyList())
    }

    private fun persistCustomMacros(context: Context, list: List<SkydiveMacro>) {
        context.applicationContext
            .getSharedPreferences(PREFS_MACROS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_MACROS, json.encodeToString(list))
            .apply()
    }
}
