package ai.skydive.agent.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Clean-room Full On-Device Agent Memory System for Skydive Android v3.0
 * (architecturally inspired by AntiGem's `pkg/memory`, written from scratch in Kotlin).
 *
 * Features:
 * - Named human-readable Markdown memories (`filesDir/skydive_memory/global/<slug>.md`) + `INDEX.md`
 * - Two modes:
 *     - `always`: pinned preferences/rules injected in full into every prompt
 *     - `passive`: smart-ranked per query (3x weight on name/description, 1x on text) so on-device Qwen stays fast
 * - Safe ```` ```skydive-memory ... ``` ```` fenced reply blocks parsed, redacted, applied once (SHA-1 key),
 *   stripped cleanly from chat bubbles/TTS, and undoable with 1 tap!
 * - Automatic secret redaction (blocks API keys, tokens, passwords, OTPs, private keys)
 * - Opt-in cleaned past-chat history archive (`filesDir/skydive_memory/history/<date>.md`) with search
 * - Shared seamlessly with AntiGem over MCP (`memory_list`, `memory_save`, `memory_delete`, `memory_search`, `memory_undo`).
 */
enum class MemoryMode(val wire: String, val label: String) {
    ALWAYS("always", "Always"),
    PASSIVE("passive", "Smart");

    companion object {
        fun fromWire(raw: String?, fallback: MemoryMode = PASSIVE): MemoryMode = when (raw?.trim()?.lowercase(Locale.US)) {
            "always", "pinned", "default", "always-on" -> ALWAYS
            "passive", "smart", "on-demand", "relevant" -> PASSIVE
            else -> fallback
        }
    }
}

data class AgentMemoryItem(
    val id: String,          // e.g. "global/hinglish-tone.md"
    val file: String,        // e.g. "hinglish-tone.md"
    val mode: MemoryMode,
    val description: String,
    val text: String,
    val updatedMs: Long,
    val source: String = "user" // "user" | "jarvis" | "antigem"
)

data class MemoryBlockResult(
    val key: String,
    val action: String, // "saved" | "updated" | "deleted" | "error"
    val id: String,
    val description: String,
    val error: String = "",
    val undone: Boolean = false
)

@Serializable
private data class MemoryFileChange(
    val id: String,
    val prevRaw: String? = null
)

@Serializable
private data class AppliedMemoryBlockRecord(
    val key: String,
    val action: String,
    val id: String,
    val description: String,
    val error: String = "",
    val atMs: Long,
    val undone: Boolean = false,
    val changes: List<MemoryFileChange> = emptyList()
)

@Serializable
private data class MemoryStateData(
    val enabled: Boolean = true,
    val saveHistory: Boolean = false,
    val applied: List<AppliedMemoryBlockRecord> = emptyList()
)

object MemoryStore {

    const val BLOCK_LANG = "skydive-memory"
    private const val MAX_ALWAYS_CHARS_FULL = 2400
    private const val MAX_ALWAYS_CHARS_COMPACT = 600
    private const val MAX_APPLIED_RECORDS = 100
    private const val MAX_HISTORY_FILES = 60

    private val BLOCK_REGEX = Regex("(?ms)^[ \\t]*```$BLOCK_LANG[^\\n]*\\n([\\s\\S]*?)^[ \\t]*```[ \\t]*\\n?")
    private val SECRET_VALUE_REGEX = Regex(
        "(?i)(sk_car_[A-Za-z0-9_-]+|AIza[0-9A-Za-z_-]{20,}|AQ\\.[0-9A-Za-z_-]{20,}|gsk_[A-Za-z0-9_-]{16,}|sk-or-v1-[A-Za-z0-9_-]{16,}|sk-[A-Za-z0-9_-]{20,}|eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}|ghp_[A-Za-z0-9]{16,}|-----BEGIN [A-Z ]*PRIVATE KEY-----)"
    )
    private val SENSITIVE_WORD_REGEX = Regex("(?i)(?<![A-Za-z0-9])(password|passcode|otp|cvv|pin[_\\s-]*code|api[_\\s-]*key|secret[_\\s-]*key|bearer[_\\s-]+token)(?![A-Za-z0-9])")
    private val KNOWN_KEYS = setOf("file", "name", "mode", "scope", "description", "delete")
    private val STOP_WORDS = setOf(
        "the", "and", "for", "are", "but", "not", "you", "your", "with", "this", "that",
        "from", "have", "has", "had", "was", "were", "will", "would", "can", "could",
        "about", "what", "when", "where", "which", "who", "why", "how", "all", "any",
        "some", "more", "most", "just", "also", "please", "want", "need", "make", "like",
        "hey", "hello", "hi", "tell", "show", "give", "save", "remember", "forget"
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Volatile
    private var stateLoadedForDir: String? = null
    private var stateData = MemoryStateData()

    private val _items = MutableStateFlow<List<AgentMemoryItem>>(emptyList())
    val items: StateFlow<List<AgentMemoryItem>> = _items.asStateFlow()

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _saveHistory = MutableStateFlow(false)
    val saveHistory: StateFlow<Boolean> = _saveHistory.asStateFlow()

    private val _lastUndoable = MutableStateFlow<MemoryBlockResult?>(null)
    val lastUndoable: StateFlow<MemoryBlockResult?> = _lastUndoable.asStateFlow()

    private fun rootDir(context: Context): File =
        File(context.applicationContext.filesDir, "skydive_memory")

    private fun globalDir(context: Context): File = File(rootDir(context), "global")
    private fun historyDir(context: Context): File = File(rootDir(context), "history")
    private fun stateFile(context: Context): File = File(rootDir(context), ".state.json")
    private fun indexFile(context: Context): File = File(rootDir(context), "INDEX.md")

    private fun ensureLoadedLocked(context: Context) {
        val rootPath = rootDir(context).absolutePath
        if (stateLoadedForDir == rootPath) return
        stateLoadedForDir = rootPath
        stateData = runCatching {
            val f = stateFile(context)
            if (f.exists()) json.decodeFromString<MemoryStateData>(f.readText()) else MemoryStateData()
        }.getOrDefault(MemoryStateData())
        _enabled.value = stateData.enabled
        _saveHistory.value = stateData.saveHistory
        refreshSnapshotLocked(context)
    }

    private fun persistStateLocked(context: Context) {
        val trimmed = if (stateData.applied.size > MAX_APPLIED_RECORDS) {
            stateData.copy(applied = stateData.applied.takeLast(MAX_APPLIED_RECORDS))
        } else {
            stateData
        }
        stateData = trimmed
        atomicWrite(stateFile(context), json.encodeToString(trimmed))
    }

    private fun atomicWrite(target: File, content: String) {
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        }
    }

    fun slugify(raw: String, maxLen: Int = 48): String {
        val base = raw.trim()
            .removeSuffix(".md")
            .removeSuffix(".MD")
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .lowercase(Locale.US)
        val out = StringBuilder()
        var dash = false
        for (ch in base) {
            if (out.length >= maxLen) break
            if (ch.isLetterOrDigit() || ch == '_') {
                out.append(ch)
                dash = false
            } else if (!dash && out.isNotEmpty()) {
                out.append('-')
                dash = true
            }
        }
        val cleaned = out.toString().trim('-')
        return if (cleaned.isEmpty() || cleaned == "index") "" else cleaned
    }

    fun cleanFileName(raw: String, fallbackSeed: String = ""): String {
        val s = slugify(raw).ifEmpty { slugify(fallbackSeed.take(40)) }
        return if (s.isEmpty()) "note-${System.currentTimeMillis() % 10000}.md" else "$s.md"
    }

    fun isValidId(id: String): Boolean {
        val parts = id.split('/')
        return parts.size == 2 &&
            parts[0] == "global" &&
            parts[1].endsWith(".md") &&
            parts[1] != ".md" &&
            !parts[1].contains("..") &&
            !parts[1].contains('\\')
    }

    fun containsBlockedSecret(raw: String): Boolean =
        SECRET_VALUE_REGEX.containsMatchIn(raw) || SENSITIVE_WORD_REGEX.containsMatchIn(raw)

    fun redactSecrets(raw: String): String =
        SECRET_VALUE_REGEX.replace(raw, "[REDACTED]")

    private fun renderMarkdown(item: AgentMemoryItem): String = buildString {
        appendLine("---")
        appendLine("description: ${item.description.replace('\n', ' ').trim()}")
        appendLine("mode: ${item.mode.wire}")
        appendLine("updated: ${item.updatedMs}")
        appendLine("source: ${item.source}")
        appendLine("---")
        append(item.text.trim())
        append('\n')
    }

    private fun parseMarkdown(id: String, raw: String, fallbackModMs: Long): AgentMemoryItem {
        val file = id.substringAfter('/')
        var description = ""
        var mode = MemoryMode.PASSIVE
        var updatedMs = fallbackModMs
        var source = "user"
        val normalized = raw.replace("\r\n", "\n")
        val lines = normalized.lines()
        var bodyStart = 0
        if (lines.size >= 3 && lines[0].trim() == "---") {
            val end = lines.drop(1).indexOfFirst { it.trim() == "---" }.let { if (it >= 0) it + 1 else -1 }
            if (end > 0) {
                bodyStart = end + 1
                for (ln in lines.subList(1, end)) {
                    val idx = ln.indexOf(':')
                    if (idx <= 0) continue
                    val k = ln.substring(0, idx).trim().lowercase(Locale.US)
                    val v = ln.substring(idx + 1).trim()
                    when (k) {
                        "description" -> description = v
                        "mode" -> mode = MemoryMode.fromWire(v)
                        "updated" -> updatedMs = v.toLongOrNull() ?: fallbackModMs
                        "source" -> if (v.isNotBlank()) source = v
                    }
                }
            }
        }
        val body = lines.drop(bodyStart).joinToString("\n").trim()
        val finalDesc = description.ifBlank { body.lineSequence().firstOrNull()?.take(90).orEmpty() }
        return AgentMemoryItem(id, file, mode, finalDesc, body, updatedMs, source)
    }

    private fun readAllLocked(context: Context): List<AgentMemoryItem> {
        val dir = globalDir(context)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".md") && !f.name.startsWith('.') }
            ?: return emptyList()
        return files.mapNotNull { f ->
            runCatching {
                val id = "global/${f.name}"
                parseMarkdown(id, f.readText(), f.lastModified())
            }.getOrNull()
        }.sortedByDescending { it.updatedMs }
    }

    private fun writeIndexLocked(context: Context, all: List<AgentMemoryItem>) {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val md = buildString {
            appendLine("# JARVIS AI Agent Memory")
            appendLine()
            if (all.isEmpty()) {
                appendLine("No memories saved yet.")
            } else {
                for (m in all) {
                    appendLine("- ${m.id} · ${m.mode.wire} · ${m.description.replace('\n', ' ')} · ${fmt.format(Date(m.updatedMs))}")
                }
            }
        }
        atomicWrite(indexFile(context), md)
    }

    private fun refreshSnapshotLocked(context: Context) {
        val all = readAllLocked(context)
        _items.value = all
        val last = stateData.applied.lastOrNull { !it.undone && it.action != "error" }
        _lastUndoable.value = last?.let {
            MemoryBlockResult(it.key, it.action, it.id, it.description, it.error, it.undone)
        }
        writeIndexLocked(context, all)
    }

    // --- Public CRUD & Settings ---

    fun setEnabled(context: Context, on: Boolean) = synchronized(lock) {
        ensureLoadedLocked(context)
        stateData = stateData.copy(enabled = on)
        _enabled.value = on
        persistStateLocked(context)
    }

    fun setSaveHistory(context: Context, on: Boolean) = synchronized(lock) {
        ensureLoadedLocked(context)
        stateData = stateData.copy(saveHistory = on)
        _saveHistory.value = on
        persistStateLocked(context)
    }

    fun listAll(context: Context): List<AgentMemoryItem> = synchronized(lock) {
        ensureLoadedLocked(context)
        _items.value
    }

    fun saveMemory(
        context: Context,
        name: String,
        text: String,
        mode: MemoryMode = MemoryMode.PASSIVE,
        description: String = "",
        source: String = "user",
        recordUndoKey: String? = null
    ): AgentMemoryItem? {
        val trimmed = text.trim()
        if (trimmed.length < 2 || containsBlockedSecret(trimmed)) return null
        synchronized(lock) {
            ensureLoadedLocked(context)
            val file = cleanFileName(name, fallbackSeed = description.ifBlank { trimmed })
            val id = "global/$file"
            val target = File(globalDir(context), file)
            val prevRaw = if (target.exists()) target.readText() else null
            val existing = prevRaw?.let { parseMarkdown(id, it, target.lastModified()) }
            val cleanDesc = description.trim().ifBlank {
                existing?.description?.takeIf { it.isNotBlank() } ?: trimmed.lineSequence().first().take(90)
            }
            val item = AgentMemoryItem(
                id = id,
                file = file,
                mode = mode,
                description = redactSecrets(cleanDesc),
                text = redactSecrets(trimmed),
                updatedMs = System.currentTimeMillis(),
                source = source
            )
            atomicWrite(target, renderMarkdown(item))
            if (recordUndoKey != null) {
                val rec = AppliedMemoryBlockRecord(
                    key = recordUndoKey,
                    action = if (prevRaw == null) "saved" else "updated",
                    id = id,
                    description = item.description,
                    atMs = item.updatedMs,
                    changes = listOf(MemoryFileChange(id, prevRaw))
                )
                stateData = stateData.copy(applied = stateData.applied + rec)
                persistStateLocked(context)
            }
            refreshSnapshotLocked(context)
            return item
        }
    }

    fun toggleMode(context: Context, id: String): AgentMemoryItem? = synchronized(lock) {
        ensureLoadedLocked(context)
        if (!isValidId(id)) return null
        val file = File(rootDir(context), id)
        if (!file.exists()) return null
        val cur = parseMarkdown(id, file.readText(), file.lastModified())
        val next = cur.copy(
            mode = if (cur.mode == MemoryMode.ALWAYS) MemoryMode.PASSIVE else MemoryMode.ALWAYS,
            updatedMs = System.currentTimeMillis()
        )
        atomicWrite(file, renderMarkdown(next))
        refreshSnapshotLocked(context)
        next
    }

    fun deleteByIdOrQuery(
        context: Context,
        idOrQuery: String,
        recordUndoKey: String? = null
    ): Int {
        val q = idOrQuery.trim()
        if (q.isEmpty()) return 0
        synchronized(lock) {
            ensureLoadedLocked(context)
            val all = readAllLocked(context)
            val targets = if (isValidId(q)) {
                all.filter { it.id == q }
            } else {
                val slug = slugify(q)
                val exact = all.filter { it.file == "$slug.md" || it.file.removeSuffix(".md").equals(slug, true) }
                exact.ifEmpty {
                    val low = q.lowercase(Locale.US)
                    all.filter {
                        it.file.lowercase(Locale.US).contains(low) ||
                            it.description.lowercase(Locale.US).contains(low) ||
                            it.text.lowercase(Locale.US).contains(low)
                    }
                }
            }
            if (targets.isEmpty()) return 0
            val changes = ArrayList<MemoryFileChange>()
            for (t in targets) {
                val f = File(rootDir(context), t.id)
                if (f.exists()) {
                    changes.add(MemoryFileChange(t.id, f.readText()))
                    f.delete()
                }
            }
            if (recordUndoKey != null && changes.isNotEmpty()) {
                val rec = AppliedMemoryBlockRecord(
                    key = recordUndoKey,
                    action = "deleted",
                    id = targets.first().id,
                    description = targets.first().description,
                    atMs = System.currentTimeMillis(),
                    changes = changes
                )
                stateData = stateData.copy(applied = stateData.applied + rec)
                persistStateLocked(context)
            }
            refreshSnapshotLocked(context)
            return changes.size
        }
    }

    /** Undoes the most recent (or specified key's) AI-saved/updated/deleted memory block. */
    fun undo(context: Context, key: String? = null): MemoryBlockResult? = synchronized(lock) {
        ensureLoadedLocked(context)
        val idx = if (key.isNullOrBlank()) {
            stateData.applied.indexOfLast { !it.undone && it.action != "error" }
        } else {
            stateData.applied.indexOfLast { it.key == key && !it.undone && it.action != "error" }
        }
        if (idx < 0) return null
        val rec = stateData.applied[idx]
        for (chg in rec.changes.asReversed()) {
            if (!isValidId(chg.id)) continue
            val f = File(rootDir(context), chg.id)
            if (chg.prevRaw == null) f.delete() else atomicWrite(f, chg.prevRaw)
        }
        val updatedRec = rec.copy(undone = true)
        val nextList = stateData.applied.toMutableList()
        nextList[idx] = updatedRec
        stateData = stateData.copy(applied = nextList)
        persistStateLocked(context)
        refreshSnapshotLocked(context)
        MemoryBlockResult(updatedRec.key, updatedRec.action, updatedRec.id, updatedRec.description, undone = true)
    }

    // --- Fenced ```skydive-memory Block Extraction, Stripping & Application ---

    fun stripMemoryBlocks(text: String): String =
        if (!text.contains(BLOCK_LANG, ignoreCase = true)) text
        else BLOCK_REGEX.replace(text, "").replace(Regex("\n{3,}"), "\n\n").trim()

    fun findMemoryBlockBodies(text: String): List<String> =
        if (!text.contains(BLOCK_LANG, ignoreCase = true)) emptyList()
        else BLOCK_REGEX.findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()

    private fun blockKey(body: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest(body.replace("\r", "").trim().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun applyBlocksFromReply(context: Context, replyText: String, source: String = "jarvis"): List<MemoryBlockResult> {
        val bodies = findMemoryBlockBodies(replyText)
        if (bodies.isEmpty()) return emptyList()
        val results = ArrayList<MemoryBlockResult>(bodies.size)
        for (body in bodies) {
            val key = blockKey(body)
            val alreadyApplied = synchronized(lock) {
                ensureLoadedLocked(context)
                stateData.applied.any { it.key == key }
            }
            if (alreadyApplied) continue

            var file = ""
            var mode = MemoryMode.PASSIVE
            var desc = ""
            var isDelete = false
            val lines = body.replace("\r", "").lines()
            var bodyFrom = lines.size
            for ((i, rawLine) in lines.withIndex()) {
                val t = rawLine.trim()
                if (t == "---") {
                    bodyFrom = i + 1
                    break
                }
                if (t.isEmpty()) continue
                val colon = t.indexOf(':')
                val k = if (colon > 0) t.substring(0, colon).trim().lowercase(Locale.US) else ""
                if (k !in KNOWN_KEYS) {
                    bodyFrom = i
                    break
                }
                val v = t.substring(colon + 1).trim()
                when (k) {
                    "file", "name" -> file = v
                    "mode" -> mode = MemoryMode.fromWire(v)
                    "description" -> desc = v
                    "delete" -> isDelete = v.equals("true", true) || v.equals("yes", true)
                }
            }
            val memText = if (bodyFrom < lines.size) lines.drop(bodyFrom).joinToString("\n").trim() else ""
            if (isDelete) {
                val count = deleteByIdOrQuery(context, file, recordUndoKey = key)
                results.add(
                    if (count > 0) MemoryBlockResult(key, "deleted", "global/${cleanFileName(file)}", desc.ifBlank { file })
                    else MemoryBlockResult(key, "error", "", "", error = "No memory named $file")
                )
            } else {
                val saved = saveMemory(context, file, memText, mode, desc, source = source, recordUndoKey = key)
                results.add(
                    if (saved != null) MemoryBlockResult(key, "saved", saved.id, saved.description)
                    else MemoryBlockResult(key, "error", "", "", error = "Blocked empty or sensitive memory")
                )
            }
        }
        return results
    }

    // --- Smart Query Ranking & Prompt Context Builder ---

    private fun tokenize(raw: String): Set<String> =
        raw.lowercase(Locale.US)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .map { w ->
                when {
                    w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
                    w.length > 5 && w.endsWith("ies") -> w.dropLast(3) + "y"
                    w.length > 4 && w.endsWith("ed") -> w.dropLast(2)
                    w.length > 4 && w.endsWith("s") -> w.dropLast(1)
                    else -> w
                }
            }.toSet()

    fun searchRanked(context: Context, query: String, limit: Int = 8): List<AgentMemoryItem> {
        val all = listAll(context)
        if (all.isEmpty()) return emptyList()
        val qTokens = tokenize(query)
        return all.map { item ->
            var score = 0
            if (qTokens.isNotEmpty()) {
                val headTokens = tokenize(item.file.removeSuffix(".md") + " " + item.description)
                val bodyTokens = tokenize(item.text)
                for (tok in qTokens) {
                    if (tok in headTokens) score += 3
                    else if (tok in bodyTokens) score += 1
                }
            }
            item to score
        }.sortedWith(
            compareByDescending<Pair<AgentMemoryItem, Int>> { it.second }
                .thenByDescending { it.first.mode == MemoryMode.ALWAYS }
                .thenByDescending { it.first.updatedMs }
        ).filter { qTokens.isEmpty() || it.second > 0 }
            .take(limit)
            .map { it.first }
    }

    /**
     * Builds the compact or full prompt context (AntiGem style: `always` in full + top ranked `passive`).
     */
    fun buildPromptContext(
        context: Context,
        userMessage: String = "",
        compact: Boolean = false
    ): String {
        val all = synchronized(lock) {
            ensureLoadedLocked(context)
            if (!stateData.enabled) return ""
            _items.value
        }
        val sb = StringBuilder()
        val always = all.filter { it.mode == MemoryMode.ALWAYS }
        val passive = all.filter { it.mode == MemoryMode.PASSIVE }
        val budget = if (compact) MAX_ALWAYS_CHARS_COMPACT else MAX_ALWAYS_CHARS_FULL
        var used = 0

        if (always.isNotEmpty()) {
            val pickedAlways = ArrayList<String>()
            for (m in always) {
                if (used + m.text.length > budget && used > 0) break
                used += m.text.length
                pickedAlways.add(if (compact) m.text.take(120) else "- ${m.description}: ${m.text}")
            }
            if (pickedAlways.isNotEmpty()) {
                sb.append(if (compact) "Always follow: ${pickedAlways.joinToString("; ")}" else "ALWAYS APPLY MEMORY:\n${pickedAlways.joinToString("\n")}\n")
            }
        }

        val rankedPassive = if (userMessage.isNotBlank()) {
            searchRanked(context, userMessage, limit = if (compact) 2 else 5)
                .filter { it.mode == MemoryMode.PASSIVE }
        } else {
            passive.take(if (compact) 2 else 4)
        }
        if (rankedPassive.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append(if (compact) " | " else "\n")
            sb.append(
                if (compact) "Relevant memory: ${rankedPassive.joinToString("; ") { "${it.description}: ${it.text.take(80)}" }}"
                else "RELEVANT MEMORY:\n${rankedPassive.joinToString("\n") { "- [${it.file}] ${it.description}: ${it.text}" }}\n"
            )
        }
        return sb.toString().trim()
    }

    // --- Opt-in Past Chat History Archive ---

    fun recordChatTurn(context: Context, userText: String, assistantReply: String) {
        val cleanUser = redactSecrets(userText.trim())
        val cleanReply = redactSecrets(stripMemoryBlocks(assistantReply).trim())
        if (cleanUser.isEmpty() && cleanReply.isEmpty()) return
        synchronized(lock) {
            ensureLoadedLocked(context)
            if (!stateData.saveHistory) return
            val dir = historyDir(context)
            dir.mkdirs()
            val dayName = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date())
            val timeLabel = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            val file = File(dir, "$dayName.md")
            val entry = buildString {
                if (!file.exists()) appendLine("# JARVIS AI Chat History — $dayName\n")
                appendLine("**$timeLabel You:** $cleanUser")
                if (cleanReply.isNotEmpty()) appendLine("**$timeLabel JARVIS AI:** $cleanReply")
                appendLine()
            }
            runCatching { file.appendText(entry) }
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".md") }?.sortedByDescending { it.name }.orEmpty()
            if (files.size > MAX_HISTORY_FILES) {
                files.drop(MAX_HISTORY_FILES).forEach { runCatching { it.delete() } }
            }
        }
    }

    fun searchHistory(context: Context, query: String, limit: Int = 6): List<String> = synchronized(lock) {
        ensureLoadedLocked(context)
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return emptyList()
        val files = historyDir(context).listFiles { f -> f.isFile && f.name.endsWith(".md") }
            ?.sortedByDescending { it.name }.orEmpty()
        val hits = ArrayList<String>()
        for (f in files) {
            val lines = runCatching { f.readLines() }.getOrDefault(emptyList())
            for (ln in lines) {
                if (ln.lowercase(Locale.US).contains(q)) {
                    hits.add("[${f.name.removeSuffix(".md")}] ${ln.take(160)}")
                    if (hits.size >= limit) return hits
                }
            }
        }
        hits
    }

    fun clearHistory(context: Context) = synchronized(lock) {
        ensureLoadedLocked(context)
        historyDir(context).listFiles()?.forEach { runCatching { it.delete() } }
    }

    fun historyCount(context: Context): Int = synchronized(lock) {
        ensureLoadedLocked(context)
        historyDir(context).listFiles { f -> f.isFile && f.name.endsWith(".md") }?.size ?: 0
    }

    internal fun resetForTest(context: Context) {
        synchronized(lock) {
            rootDir(context).deleteRecursively()
            stateLoadedForDir = null
            stateData = MemoryStateData()
            _items.value = emptyList()
            _enabled.value = true
            _saveHistory.value = false
            _lastUndoable.value = null
        }
    }
}
