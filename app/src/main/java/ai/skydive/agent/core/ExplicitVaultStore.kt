package ai.skydive.agent.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class PinnedNote(
    val key: String,
    val content: String,
    val updatedAt: Long
)

data class ExplicitReminder(
    val id: Long,
    val task: String,
    val dueDateIso: String
)

/**
 * Command-Only Slim Vault (`jarvis_slim_vault.db`, `<16 KB` storage cap).
 *
 * - ZERO automatic chat-history logging (eliminates DB bloat & slow prompt startup).
 * - Saves notes ONLY when the user explicitly asks to remember something (capped at 50 short notes,
 *   auto-trimming the oldest entries).
 * - RAM `ConcurrentHashMap` index + background `Channel` writer queue so disk I/O never touches
 *   the audio or WebSocket startup path.
 * - Reuses [MemoryStore]'s secret-blocking/redaction guard.
 */
class ExplicitVaultStore(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    companion object {
        const val DB_NAME = "jarvis_slim_vault.db"
        const val DB_VERSION = 1
        const val MAX_PINNED_NOTES = 50
        const val MAX_NOTE_LENGTH = 160

        @Volatile
        private var instance: ExplicitVaultStore? = null

        fun getInstance(context: Context): ExplicitVaultStore {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                instance ?: ExplicitVaultStore(context.applicationContext).also { instance = it }
            }
        }

        internal fun resetInstanceForTest() {
            synchronized(this) {
                instance?.shutdown()
                instance = null
            }
        }
    }

    fun shutdown() {
        writeQueue.close()
        runCatching { bgScope.cancel() }
        runCatching { close() }
    }

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeQueue = Channel<() -> Unit>(Channel.UNLIMITED)

    private val ramNotes = ConcurrentHashMap<String, PinnedNote>()
    private val isHydrated = AtomicBoolean(false)

    @Volatile
    var cachedUserName: String? = null
        private set

    @Volatile
    var cachedVibe: String = "ADAPTIVE"
        private set

    init {
        bgScope.launch {
            purgeLegacyBloatedDatabasesOnce()
            for (task in writeQueue) {
                runCatching { task() }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE user_meta (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                user_name TEXT,
                vibe TEXT NOT NULL DEFAULT 'ADAPTIVE'
            )
            """.trimIndent()
        )
        db.execSQL("INSERT INTO user_meta (id, vibe) VALUES (1, 'ADAPTIVE')")

        // Explicit-only pinned notes (NO chat history table!)
        db.execSQL(
            """
            CREATE TABLE explicit_notes (
                note_key TEXT PRIMARY KEY,
                content TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE explicit_reminders (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                task TEXT NOT NULL,
                due_date_iso TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS user_meta")
        db.execSQL("DROP TABLE IF EXISTS explicit_notes")
        db.execSQL("DROP TABLE IF EXISTS explicit_reminders")
        onCreate(db)
    }

    private fun purgeLegacyBloatedDatabasesOnce() {
        val prefs = appContext.getSharedPreferences("jarvis_slim_boot", Context.MODE_PRIVATE)
        if (prefs.getBoolean("legacy_purged_v1", false)) return
        listOf("jarvis_cognitive_v2.db", "jarvis_memory.db").forEach { oldDb ->
            runCatching { appContext.deleteDatabase(oldDb) }
        }
        prefs.edit().putBoolean("legacy_purged_v1", true).apply()
    }

    suspend fun hydrateInBackgroundIfNeeded() = withContext(Dispatchers.IO) {
        if (isHydrated.get()) return@withContext
        runCatching {
            readableDatabase.rawQuery("SELECT user_name, vibe FROM user_meta WHERE id = 1", null).use { c ->
                if (c.moveToFirst()) {
                    cachedUserName = c.getString(0)?.takeIf { it.isNotBlank() }
                    cachedVibe = c.getString(1)?.takeIf { it.isNotBlank() } ?: "ADAPTIVE"
                }
            }
            readableDatabase.rawQuery(
                "SELECT note_key, content, updated_at FROM explicit_notes ORDER BY updated_at DESC LIMIT ?",
                arrayOf(MAX_PINNED_NOTES.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val k = c.getString(0)
                    ramNotes[k] = PinnedNote(k, c.getString(1), c.getLong(2))
                }
            }
        }
        isHydrated.set(true)
    }

    fun noteCount(): Int = ramNotes.size

    fun pinExplicitNoteAsync(rawKey: String, rawContent: String): Boolean {
        val key = rawKey.trim().lowercase(Locale.US).take(40)
        val raw = rawContent.trim().take(MAX_NOTE_LENGTH)
        if (key.isBlank() || raw.isBlank()) return false
        if (MemoryStore.containsBlockedSecret(raw) || MemoryStore.containsBlockedSecret(key)) return false
        val content = MemoryStore.redactSecrets(raw)

        val now = System.currentTimeMillis()
        ramNotes[key] = PinnedNote(key, content, now)
        HighlightMemoryStore.remember(appContext,key,"$key: $content")

        while (ramNotes.size > MAX_PINNED_NOTES) {
            val oldestKey = ramNotes.values.minByOrNull { it.updatedAt }?.key ?: break
            ramNotes.remove(oldestKey)
        }

        writeQueue.trySend {
            val cv = ContentValues().apply {
                put("note_key", key)
                put("content", content)
                put("updated_at", now)
            }
            writableDatabase.insertWithOnConflict(
                "explicit_notes", null, cv, SQLiteDatabase.CONFLICT_REPLACE
            )
            writableDatabase.execSQL(
                """
                DELETE FROM explicit_notes WHERE note_key NOT IN (
                    SELECT note_key FROM explicit_notes ORDER BY updated_at DESC LIMIT $MAX_PINNED_NOTES
                )
                """.trimIndent()
            )
        }
        return true
    }

    fun forgetExplicitNoteAsync(queryOrKey: String): Int {
        val q = queryOrKey.trim().lowercase(Locale.US)
        if (q.isBlank()) return 0
        val matching = ramNotes.values
            .filter { it.key.contains(q) || it.content.lowercase(Locale.US).contains(q) }
            .map { it.key }
        matching.forEach { ramNotes.remove(it); HighlightMemoryStore.forget(appContext,it) }

        writeQueue.trySend {
            val pattern = "%$q%"
            writableDatabase.delete(
                "explicit_notes",
                "note_key LIKE ? OR LOWER(content) LIKE ?",
                arrayOf(pattern, pattern)
            )
        }
        return matching.size
    }

    fun updateProfileAsync(name: String?, vibe: String?) {
        name?.trim()?.takeIf { it.isNotBlank() && !MemoryStore.containsBlockedSecret(it) }?.let {
            cachedUserName = it.take(48)
        }
        vibe?.trim()?.uppercase(Locale.US)?.takeIf {
            it in setOf("ADAPTIVE", "FRIENDLY", "RESPECTFUL", "PROFESSIONAL", "CREATIVE_BUDDY")
        }?.let { cachedVibe = it }

        writeQueue.trySend {
            val cv = ContentValues().apply {
                cachedUserName?.let { put("user_name", it) }
                put("vibe", cachedVibe)
            }
            writableDatabase.update("user_meta", cv, "id = 1", null)
        }
    }

    fun scheduleReminderAsync(task: String, dueDateIso: String): Boolean {
        val raw = task.trim().take(MAX_NOTE_LENGTH)
        val date = dueDateIso.trim()
        if (raw.isBlank() || !Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(date)) return false
        val safeTask = MemoryStore.redactSecrets(raw)
        writeQueue.trySend {
            val cv = ContentValues().apply {
                put("task", safeTask)
                put("due_date_iso", date)
            }
            writableDatabase.insert("explicit_reminders", null, cv)
        }
        return true
    }

    /**
     * Pops today's due reminders and deletes them immediately (zero leftover clutter).
     */
    suspend fun popTodayRemindersInBackground(todayOverride: String? = null): List<ExplicitReminder> =
        withContext(Dispatchers.IO) {
            val today = todayOverride ?: LocalDate.now(ZoneId.systemDefault()).toString()
            val due = ArrayList<ExplicitReminder>()
            runCatching {
                readableDatabase.rawQuery(
                    "SELECT id, task, due_date_iso FROM explicit_reminders WHERE due_date_iso <= ? ORDER BY due_date_iso ASC",
                    arrayOf(today)
                ).use { c ->
                    while (c.moveToNext()) {
                        due.add(ExplicitReminder(c.getLong(0), c.getString(1), c.getString(2)))
                    }
                }
                if (due.isNotEmpty()) {
                    writableDatabase.delete("explicit_reminders", "due_date_iso <= ?", arrayOf(today))
                }
            }
            due
        }

    fun buildCompactMemoryDigestFromRam(): String {
        val sorted = ramNotes.values.sortedByDescending { it.updatedAt }.take(HighlightMemoryStore.MAX_HIGHLIGHTS)
        if (sorted.isEmpty() && cachedUserName.isNullOrBlank()) return ""
        val nameLine = cachedUserName?.let { "User Name: $it (Vibe: $cachedVibe)\n" }.orEmpty()
        val notesBlock = sorted.joinToString("\n") { ("- "+it.key+": "+it.content).take(HighlightMemoryStore.MAX_CHARS) }
        return "$nameLine$notesBlock".trim()
    }

    internal fun clearForTest() {
        ramNotes.clear()
        cachedUserName = null
        cachedVibe = "ADAPTIVE"
        isHydrated.set(false)
        runCatching {
            writableDatabase.delete("explicit_notes", null, null)
            writableDatabase.delete("explicit_reminders", null, null)
            writableDatabase.execSQL("UPDATE user_meta SET user_name = NULL, vibe = 'ADAPTIVE' WHERE id = 1")
        }
    }
}
