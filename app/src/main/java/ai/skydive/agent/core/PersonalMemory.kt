package ai.skydive.agent.core

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PersonalMemoryState(
    val lastMediaQuery: String = "",
    val lastMediaPkg: String = "",
    val lastMediaAtMs: Long = 0L,
    val recentMedia: List<String> = emptyList()
)

/**
 * Facade uniting quick media recall ("play it again") with the full Markdown-backed
 * [MemoryStore] (`always` / `passive` named memories, secret redaction, undo, history search).
 */
object PersonalMemory {

    private const val FILE_NAME = "skydive_personal_memory.json"
    private const val MAX_RECENT_MEDIA = 12
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var loaded = false
    private var state = PersonalMemoryState()

    private fun memFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val f = memFile(context)
            if (f.exists()) {
                state = json.decodeFromString<PersonalMemoryState>(f.readText())
            }
        }
    }

    private fun persistLocked(context: Context) {
        runCatching { memFile(context).writeText(json.encodeToString(state)) }
    }

    fun recordMedia(context: Context, query: String, appPkg: String = "") {
        val clean = query.trim().take(80)
        if (clean.length < 2 || MemoryStore.containsBlockedSecret(clean)) return
        synchronized(lock) {
            ensureLoaded(context)
            val dedup = (listOf(clean) + state.recentMedia.filterNot { it.equals(clean, ignoreCase = true) })
                .take(MAX_RECENT_MEDIA)
            state = state.copy(
                lastMediaQuery = clean,
                lastMediaPkg = appPkg.trim(),
                lastMediaAtMs = System.currentTimeMillis(),
                recentMedia = dedup
            )
            persistLocked(context)
        }
    }

    fun lastMedia(context: Context): Pair<String, String>? = synchronized(lock) {
        ensureLoaded(context)
        if (state.lastMediaQuery.isBlank()) null else state.lastMediaQuery to state.lastMediaPkg
    }

    fun rememberFact(
        context: Context,
        fact: String,
        mode: MemoryMode = MemoryMode.PASSIVE,
        source: String = "user"
    ): Boolean {
        val clean = fact.trim().replace(Regex("\\s+"), " ").take(400)
        if (clean.length < 3) return false
        val name = MemoryStore.slugify(clean.split(Regex("\\s+")).take(4).joinToString("-"))
        return MemoryStore.saveMemory(
            context = context,
            name = name,
            text = clean,
            mode = mode,
            description = clean.take(90),
            source = source
        ) != null
    }

    fun forgetFactMatching(context: Context, query: String): Int {
        val removed = MemoryStore.deleteByIdOrQuery(context, query)
        val q = query.trim().lowercase()
        if (q.isNotEmpty()) {
            synchronized(lock) {
                ensureLoaded(context)
                val clearedLast = if (state.lastMediaQuery.lowercase().contains(q)) "" else state.lastMediaQuery
                state = state.copy(
                    recentMedia = state.recentMedia.filterNot { it.lowercase().contains(q) },
                    lastMediaQuery = clearedLast,
                    lastMediaPkg = if (clearedLast.isEmpty()) "" else state.lastMediaPkg
                )
                persistLocked(context)
            }
        }
        return removed
    }

    fun listFacts(context: Context): List<String> =
        MemoryStore.listAll(context).map { it.text }

    fun recentMediaList(context: Context, limit: Int = 5): List<String> = synchronized(lock) {
        ensureLoaded(context)
        state.recentMedia.take(limit)
    }

    fun formatPromptMemory(context: Context, userMessage: String = "", compact: Boolean = false): String {
        val parts = ArrayList<String>()
        lastMedia(context)?.first?.takeIf { it.isNotBlank() }?.let {
            parts.add("Last played: $it")
        }
        val rich = MemoryStore.buildPromptContext(context, userMessage, compact = compact)
        if (rich.isNotBlank()) parts.add(rich)
        return parts.joinToString(if (compact) " | " else "\n")
    }

    internal fun resetForTest(context: Context) {
        synchronized(lock) {
            loaded = true
            state = PersonalMemoryState()
            runCatching { memFile(context).delete() }
        }
        MemoryStore.resetForTest(context)
    }
}
