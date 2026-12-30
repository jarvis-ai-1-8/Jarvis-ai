package ai.skydive.agent.overlay

/**
 * Keeps the latest ink caption until cleared, clearing overlapping boxes and auto-expiring
 * older captions after `supersededMs` (2.5 s) so screen overlays never clutter the display.
 * Adapted from `fundotinc/joyride` (MIT License).
 */
internal class InkMarks<T>(
    private val supersededMs: Long = DEFAULT_SUPERSEDED_MS,
    private val maxCaptions: Int = DEFAULT_MAX_CAPTIONS,
    private val maxMarks: Int = DEFAULT_MAX_MARKS
) {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun intersects(other: Box) =
            left < other.right && other.left < right && top < other.bottom && other.top < bottom
    }

    private data class Entry<T>(val value: T, val box: Box?, var expiresAt: Long)

    private val entries = ArrayDeque<Entry<T>>()

    val size: Int get() = entries.size

    fun forEach(action: (T) -> Unit) {
        for (entry in entries) action(entry.value)
    }

    fun items(): List<T> = entries.map { it.value }

    fun clear(): Boolean {
        if (entries.isEmpty()) return false
        entries.clear()
        return true
    }

    fun prune(now: Long): Boolean = entries.removeAll { it.expiresAt <= now }

    fun nextExpiry(): Long? {
        var earliest = Long.MAX_VALUE
        for (entry in entries) {
            if (entry.expiresAt < earliest) earliest = entry.expiresAt
        }
        return if (earliest == Long.MAX_VALUE) null else earliest
    }

    fun addStroke(value: T, now: Long) {
        prune(now)
        trimTotal()
        entries.addLast(Entry(value, null, Long.MAX_VALUE))
    }

    fun addCaption(value: T, box: Box, now: Long) {
        prune(now)
        entries.removeAll { it.box != null && it.box.intersects(box) }
        val limit = now + supersededMs
        for (entry in entries) {
            if (entry.box != null && entry.expiresAt > limit) entry.expiresAt = limit
        }
        while (entries.count { it.box != null } >= maxCaptions) {
            val oldest = entries.indexOfFirst { it.box != null }
            if (oldest >= 0) entries.removeAt(oldest) else break
        }
        trimTotal()
        entries.addLast(Entry(value, box, Long.MAX_VALUE))
    }

    private fun trimTotal() {
        while (entries.size >= maxMarks) entries.removeFirst()
    }

    companion object {
        const val DEFAULT_SUPERSEDED_MS = 2_500L
        const val DEFAULT_MAX_CAPTIONS = 2
        const val DEFAULT_MAX_MARKS = 64
    }
}
