package ai.skydive.agent.voice

import ai.skydive.agent.core.JarvisPolicy
import android.content.Context
import org.json.JSONArray

object JarvisPlan {
    private val wake = Regex("""^(?:hey\s+)?(?:jarvis|जार्विस)[,!:।\s]+""", RegexOption.IGNORE_CASE)
    private val start = Regex("""^(?:start plan|new plan|प्लान शुरू करो)[:\s]+(.+)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val separator = Regex("""\s*(?:;|\n|\s+(?:and then|then|फिर|phir)\s+)\s*""", RegexOption.IGNORE_CASE)

    fun command(input: String) = input.trim().replaceFirst(wake, "").trim()

    // Only an explicit run request may forward a saved step to the listener.
    @Synchronized
    fun route(context: Context, input: String, live: Boolean, forward: (String) -> Unit): String? {
        val text = command(input).trimEnd('.', '?', '!', '।')
        JarvisPolicy.protectCommand(context, text)?.let { return it }
        val key = text.lowercase()
        val newPlan = start.matchEntire(text)
        if (newPlan == null && key !in setOf("plan help", "show plan", "प्लान दिखाओ", "next step",
                "step done", "undo step", "run step", "clear plan")) return null
        val prefs = context.getSharedPreferences("jarvis_plan", Context.MODE_PRIVATE)
        val steps = JSONArray(prefs.getString("steps", "[]") ?: "[]")
        var index = prefs.getInt("index", 0).coerceIn(0, steps.length())
        val help = "Try “Start plan: research a topic then draft a script”. Say “show plan”, “run step”, “step done”, “undo step” or “clear plan”."
        if (key == "plan help") return help
        if (newPlan != null) {
            if (steps.length() > index) return "You have an unfinished plan. Say “show plan” or “clear plan” first."
            val parts = newPlan.groupValues[1].split(separator).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size !in 1..20 || parts.any { it.length > 500 }) return "Use 1–20 steps of up to 500 characters each."
            prefs.edit().putString("steps", JSONArray(parts).toString()).putInt("index", 0).apply()
            return "Saved ${parts.size} steps. First up: ${parts.first()}. Say “run step” or “step done”."
        }
        if (steps.length() == 0) return "No plan yet. $help"
        when (key) {
            "clear plan" -> {
                prefs.edit().clear().apply()
                return "Plan cleared. Any work already sent to AntiGem may still be running."
            }
            "show plan", "प्लान दिखाओ" -> return (0 until steps.length()).joinToString("\n") {
                val marker = if (it < index) "✓" else if (it == index) "→" else "·"
                "$marker ${it + 1}. ${steps.getString(it)}"
            }
            "undo step" -> if (index > 0) index-- else return "Already at the first step."
            "step done" -> if (index < steps.length()) index++
            "run step" -> if (index < steps.length()) {
                if (!live) return "Connect AntiGem to run this step. Your plan is saved."
                forward(steps.getString(index))
                return "Sent step ${index + 1} to AntiGem. Say “step done” after checking the result."
            }
        }
        prefs.edit().putInt("index", index).apply()
        return if (index == steps.length()) "Plan complete. All $index steps checked off."
            else "Step ${index + 1} of ${steps.length()}: ${steps.getString(index)}"
    }
}
