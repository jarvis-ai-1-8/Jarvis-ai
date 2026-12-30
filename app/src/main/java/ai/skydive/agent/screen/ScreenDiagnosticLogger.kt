package ai.skydive.agent.screen

import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Bounded diagnostic ring buffer recording every stage of screen interaction without
 * logging passwords, OTPs, or sensitive typed text.
 */
object ScreenDiagnosticLogger {

    const val MAX_EVENTS = 120

    data class Entry(
        val timestampMs: Long,
        val phase: ActionPhase,
        val level: ExecutionLevel,
        val packageName: String,
        val windowId: Int,
        val target: String,
        val score: Int,
        val gestureStatus: GestureStatus? = null,
        val reason: String = ""
    ) {
        fun format(): String = buildString {
            append(phase.name)
            if (level != ExecutionLevel.NONE) append(" [").append(level.name).append(']')
            if (packageName.isNotBlank()) append(" pkg=").append(packageName)
            if (windowId >= 0) append(" win=").append(windowId)
            if (target.isNotBlank()) append(" target=\"").append(target.take(36)).append('"')
            if (score > 0) append(" score=").append(score)
            if (gestureStatus != null) append(" gesture=").append(gestureStatus.name)
            if (reason.isNotBlank()) append(" reason=").append(reason.take(80))
        }
    }

    private val lock = Any()
    private val ring = ArrayDeque<Entry>(MAX_EVENTS)
    private val listeners = CopyOnWriteArrayList<(Entry) -> Unit>()

    fun addListener(listener: (Entry) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Entry) -> Unit) {
        listeners.remove(listener)
    }

    fun record(
        phase: ActionPhase,
        packageName: String = "",
        windowId: Int = -1,
        target: String = "",
        score: Int = 0,
        level: ExecutionLevel = ExecutionLevel.NONE,
        gestureStatus: GestureStatus? = null,
        reason: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): Entry {
        val entry = Entry(
            timestampMs = nowMs,
            phase = phase,
            level = level,
            packageName = packageName,
            windowId = windowId,
            target = target.take(48),
            score = score,
            gestureStatus = gestureStatus,
            reason = reason.take(96)
        )
        synchronized(lock) {
            if (ring.size >= MAX_EVENTS) ring.removeFirst()
            ring.addLast(entry)
        }
        for (l in listeners) runCatching { l(entry) }
        return entry
    }

    fun snapshot(limit: Int = 40): List<Entry> = synchronized(lock) {
        ring.toList().takeLast(limit.coerceIn(1, MAX_EVENTS))
    }

    fun lastFailure(): Entry? = synchronized(lock) {
        ring.lastOrNull { it.phase == ActionPhase.FAILED || it.phase == ActionPhase.CANCELLED }
    }

    fun clear() = synchronized(lock) {
        ring.clear()
    }
}
