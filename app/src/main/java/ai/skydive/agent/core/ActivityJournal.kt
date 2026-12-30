package ai.skydive.agent.core

import android.content.Context
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class JournalEntry(
    val at: Long,
    val kind: String,
    val summary: String,
    val app: String = ""
)

/**
 * Rolling 7-day local ActivityJournal & LiveContext snapshot (inspired by Arora's
 * `app/memory/activity-journal.js` + `app/context/live-context.js`).
 *
 * Injects compact live phone context (active app + recent actions) into every AntiGem MCP
 * brain request so AntiGem remembers what you just did and acts like a real human teammate.
 */
object ActivityJournal {

    private const val FILE_NAME = "skydive_activity_journal.json"
    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_ENTRIES = 200
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var loaded = false
    private val entries = ArrayList<JournalEntry>()

    private fun journalFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    private fun loadLocked(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val file = journalFile(context)
            if (file.exists()) {
                val cutoff = System.currentTimeMillis() - SEVEN_DAYS_MS
                val parsed = json.decodeFromString<List<JournalEntry>>(file.readText())
                entries.clear()
                entries.addAll(parsed.filter { it.at >= cutoff }.takeLast(MAX_ENTRIES))
            }
        }
    }

    fun record(context: Context, kind: String, summary: String, app: String = "") {
        val clean = summary.trim().take(200)
        if (clean.isEmpty()) return
        val resolvedApp = app.ifBlank { SkydiveAccessibilityService.foregroundPackage() }.take(80)
        synchronized(lock) {
            loadLocked(context)
            val now = System.currentTimeMillis()
            val cutoff = now - SEVEN_DAYS_MS
            entries.removeAll { it.at < cutoff }
            entries.add(JournalEntry(at = now, kind = kind, summary = clean, app = resolvedApp))
            while (entries.size > MAX_ENTRIES) {
                entries.removeAt(0)
            }
            val snapshot = entries.toList()
            runCatching {
                journalFile(context).writeText(json.encodeToString(snapshot))
            }
        }
    }

    fun recent(context: Context, limit: Int = 5): List<JournalEntry> = synchronized(lock) {
        loadLocked(context)
        val cutoff = System.currentTimeMillis() - SEVEN_DAYS_MS
        entries.filter { it.at >= cutoff }.takeLast(limit).reversed()
    }

    fun formatContextPrefix(context: Context, limit: Int = 4): String {
        val pkg = SkydiveAccessibilityService.foregroundPackage().substringAfterLast('.')
        val recentText = recent(context, limit)
            .joinToString(" | ") { it.summary }
        val parts = buildList {
            if (pkg.isNotBlank()) add("Active app: $pkg")
            if (recentText.isNotBlank()) add("Recent: $recentText")
        }
        return if (parts.isEmpty()) "" else "[Context: ${parts.joinToString(" · ")}]"
    }
}
