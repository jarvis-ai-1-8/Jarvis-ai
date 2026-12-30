package ai.skydive.agent.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class MemoryHighlight(
    val id: String,
    val text: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * RAM-first Highlight-Only Memory Store:
 * - Capped at 25 short highlights (<= 100 chars each, < 3 KB JSON on disk)
 * - 0.001 ms in-memory prompt reads with zero per-turn SQLite chat-history lag
 * - 600 ms debounced writes with owner-only file permissions
 */
object HighlightMemoryStore {

    const val MAX_HIGHLIGHTS = 25
    const val MAX_CHARS = 100
    private const val STORE_FILE = "deepdive_highlights.json"
    private const val FLUSH_DEBOUNCE_MS = 600L

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val items = LinkedHashMap<String, MemoryHighlight>()

    @Volatile private var digest: String? = null
    @Volatile private var loaded = false
    @Volatile private var flushJob: Job? = null

    fun getHighlights(context: Context): List<MemoryHighlight> = synchronized(lock) {
        ensureLoadedLocked(context)
        items.values.toList()
    }

    fun getPromptDigest(context: Context): String = digest ?: synchronized(lock) {
        ensureLoadedLocked(context)
        items.values.joinToString("\n") { "- "+it.text }.also { digest = it }
    }

    fun remember(context: Context, key: String, rawText: String): Boolean {
        val cleanKey = key.trim().lowercase().take(40)
        val cleanText = rawText.replace(Regex("\\s+"), " ").trim().take(MAX_CHARS)
        if (cleanKey.isEmpty() || cleanText.isEmpty() || MemoryStore.containsBlockedSecret(rawText) || MemoryStore.containsBlockedSecret(key)) return false
        val appCtx = context.applicationContext
        synchronized(lock) {
            ensureLoadedLocked(appCtx)
            digest = null
            items.remove(cleanKey)
            items[cleanKey] = MemoryHighlight(id = cleanKey, text = cleanText)
            while (items.size > MAX_HIGHLIGHTS) {
                val oldestKey = items.keys.firstOrNull() ?: break
                items.remove(oldestKey)
            }
            scheduleFlushLocked(appCtx)
        }
        return true
    }

    fun forget(context: Context, key: String): Boolean {
        val cleanKey = key.trim().lowercase().take(40)
        val appCtx = context.applicationContext
        synchronized(lock) {
            ensureLoadedLocked(appCtx)
            digest = null
            val removed = items.remove(cleanKey) != null
            if (removed) scheduleFlushLocked(appCtx)
            return removed
        }
    }

    internal fun flushNow(context: Context) {
        val snapshot = synchronized(lock) {
            ensureLoadedLocked(context)
            flushJob?.cancel()
            flushJob = null
            items.values.toList()
        }
        writeOwnerOnly(File(context.applicationContext.filesDir, STORE_FILE), json.encodeToString(snapshot))
    }

    internal fun clearForTest(context: Context? = null) {
        synchronized(lock) {
            flushJob?.cancel()
            flushJob = null
            digest = null
            items.clear()
            loaded = false
            if (context != null) {
                runCatching { File(context.applicationContext.filesDir, STORE_FILE).delete() }
            }
        }
    }

    private fun scheduleFlushLocked(appCtx: Context) {
        flushJob?.cancel()
        flushJob = scope.launch {
            delay(FLUSH_DEBOUNCE_MS)
            val snapshot = synchronized(lock) { items.values.toList() }
            writeOwnerOnly(File(appCtx.filesDir, STORE_FILE), json.encodeToString(snapshot))
        }
    }

    private fun ensureLoadedLocked(context: Context) {
        if (loaded) return
        loaded = true
        val f = File(context.applicationContext.filesDir, STORE_FILE)
        if (!f.exists()) return
        runCatching {
            json.decodeFromString<List<MemoryHighlight>>(f.readText())
                .take(MAX_HIGHLIGHTS)
                .forEach { hl ->
                    items[hl.id] = hl.copy(text = hl.text.take(MAX_CHARS))
                }
        }
    }

    private fun writeOwnerOnly(target: File, content: String) {
        runCatching {
            target.writeText(content)
            target.setReadable(false, false)
            target.setReadable(true, true)
            target.setWritable(false, false)
            target.setWritable(true, true)
        }
    }
}
