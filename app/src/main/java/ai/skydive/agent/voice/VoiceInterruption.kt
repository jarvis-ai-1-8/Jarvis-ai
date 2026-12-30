package ai.skydive.agent.voice

/** Allow one quiet phoneme in a short run of voiced 20 ms frames. */
internal class SpeechEvidence {
    private var history = 0
    fun clear() { history = 0 }
    fun accept(voiced: Boolean, protectedLaunch: Boolean): Boolean {
        history = ((history shl 1) or if (voiced) 1 else 0) and 1023
        if (!voiced) return false
        val detected = if (protectedLaunch) history == 1023 else Integer.bitCount(history and 31) >= 4
        if (detected) clear()
        return detected
    }
}

/** Ignore late server audio after local interruption without losing the new input transcript. */
internal class LiveReplyGate {
    private var streaming = false
    private var discardUntil = 0L
    @Synchronized fun interrupt(now: Long) {
        if (streaming) discardUntil = now + 1800L
        streaming = false
    }
    @Synchronized fun reset() { streaming = false; discardUntil = 0L }
    @Synchronized fun discard(now: Long) = now < discardUntil
    @Synchronized fun acceptOutput(now: Long): Boolean {
        if (discard(now)) return false
        streaming = true
        return true
    }
}
