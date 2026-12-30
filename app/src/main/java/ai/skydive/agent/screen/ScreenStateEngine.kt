package ai.skydive.agent.screen

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Maintains the latest immutable [ScreenSnapshot] while separating:
 * - [generation]: meaningful screen changes (package switch, window switch, user takeover, layout jump)
 * - [contentRevision]: harmless refreshes (clocks, unread badges, playback progress, cursor overlay)
 *
 * Background refreshes never clobber the action engine's target identity cache.
 */
object ScreenStateEngine {

    private val generationCounter = AtomicLong(1L)
    private val contentRevisionCounter = AtomicLong(1L)
    private val latestRef = AtomicReference<ScreenSnapshot?>(null)

    fun currentGeneration(): Long = generationCounter.get()
    fun currentContentRevision(): Long = contentRevisionCounter.get()
    fun latest(): ScreenSnapshot? = latestRef.get()

    fun bumpGeneration(): Long = generationCounter.incrementAndGet()

    fun publish(snapshot: ScreenSnapshot): ScreenSnapshot {
        val prev = latestRef.get()
        val rev = contentRevisionCounter.incrementAndGet()
        val gen = if (prev == null || !isHarmlessUpdate(prev, snapshot)) {
            generationCounter.incrementAndGet()
        } else {
            generationCounter.get()
        }
        val stamped = snapshot.copy(generation = gen, contentRevision = rev)
        latestRef.set(stamped)
        return stamped
    }

    fun clear() {
        latestRef.set(null)
    }

    /**
     * Harmless updates keep the same foreground package, window, rotation, and overall
     * interactive structure — e.g. changing video progress, clock ticks, loading item counts,
     * unread counters, or our own cursor overlay drawing.
     */
    fun isHarmlessUpdate(prev: ScreenSnapshot, next: ScreenSnapshot): Boolean {
        if (prev.packageName != next.packageName) return false
        if (prev.windowId != next.windowId) return false
        if (prev.rotation != next.rotation) return false
        if (prev.hasPasswordFocused != next.hasPasswordFocused) return false
        if (prev.isProtected != next.isProtected) return false
        val pAct = prev.interactiveElements
        val nAct = next.interactiveElements
        val delta = kotlin.math.abs(pAct.size - nAct.size)
        if (delta > maxOf(3, (pAct.size * 0.15).toInt())) return false
        if (pAct.isEmpty()) return nAct.isEmpty()
        val prevKeys = pAct.map { "${it.shortResourceId}|${it.bounds.left / 16},${it.bounds.top / 16}" }.toSet()
        val nextKeys = nAct.map { "${it.shortResourceId}|${it.bounds.left / 16},${it.bounds.top / 16}" }.toSet()
        val overlap = prevKeys.intersect(nextKeys).size.toFloat() / maxOf(1, prevKeys.size)
        return overlap >= 0.70f
    }

    fun sameWindow(a: ScreenSnapshot, b: ScreenSnapshot): Boolean =
        a.packageName == b.packageName && a.windowId == b.windowId
}
