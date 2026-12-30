package ai.skydive.agent.voice

/** A request to stop this answer must not end the call or stop a running phone task. */
internal object SpeechSilence {
    private val separators = Regex("""[\s,.!।?]+""")
    private val command = Regex(
        """(?:(?:please|now|ab|बस|अब|प्लीज|प्लीज़) )*(?:stop (?:speaking|talking|answering)|be (?:quiet|silent)|stay (?:quiet|silent)|quiet|silence|silent|shh+|(?:chup|silent|चुप|साइलेंट|साइलेंट्) (?:ho ?jao|ho ?ja|हो जाओ|हो जा|रहो|raho)|bolna band karo|बोलना बंद करो)(?: please)?"""
    )
    fun matches(raw: String): Boolean {
        if (raw.length > 100) return false
        val clean = raw.lowercase().replace(separators, " ").trim()
        return command.matches(JarvisPlan.command(clean))
    }
}

/** Local TTS runs outside the PCM queue. Keep its echo out of the normal mic path. */
internal object LiveFeedbackAcoustics {
    @Volatile private var until = 0L

    fun start() { until = Long.MAX_VALUE }
    fun stop(now: Long = android.os.SystemClock.elapsedRealtime()) {
        if (until == Long.MAX_VALUE) until = now + 150L
    }
    fun audible(now: Long = android.os.SystemClock.elapsedRealtime()) = now < until
}
