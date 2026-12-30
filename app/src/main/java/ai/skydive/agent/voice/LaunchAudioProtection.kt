package ai.skydive.agent.voice

import android.media.AudioTrack
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.cos

internal class LaunchWindow {
    @Volatile private var untilMs = 0L
    @Volatile private var speechUntilMs = 0L

    fun armAt(nowMs: Long) {
        speechUntilMs = 0L
        untilMs = nowMs + 2_200L
    }

    fun confirmAt(nowMs: Long) { speechUntilMs = nowMs + 450L }
    fun suppressAt(nowMs: Long): Boolean = nowMs < untilMs && nowMs >= speechUntilMs
}

internal object LaunchAudioProtection {
    private val window = LaunchWindow()
    fun arm() = window.armAt(SystemClock.elapsedRealtime())
    fun confirmSpeech() = window.confirmAt(SystemClock.elapsedRealtime())
    fun suppressInterruption() = window.suppressAt(SystemClock.elapsedRealtime())
}

/** Tokens isolate overlapping jobs so stale cleanup cannot release a newer turn. */
internal class CloudVoiceGate {
    private val owners = mutableSetOf<Any>()
    @Synchronized fun claim(owner: Any) { owners.add(owner) }
    @Synchronized fun release(owner: Any) { owners.remove(owner) }
    @Synchronized fun allowsLocal(): Boolean = owners.isEmpty()
    /** Only the session that suppressed its own reply may play its verified phone result. */
    @Synchronized fun allowsFeedback(owner: Any): Boolean = owners.size == 1 && owners.single() === owner
}

internal val cloudVoices = CloudVoiceGate()

internal object VoiceDrain {
    fun gain(step: Int): Float = 0.5f * (1f + cos(PI * step.coerceIn(0, 12) / 12).toFloat())

    fun canDrain(queued: Long, written: Long, head: Long, tailElapsed: Boolean): Boolean =
        queued == 0L && head >= written && tailElapsed

    /** Audio worker only. Never run the sleeping ramp on the main or WebSocket thread. */
    fun interrupt(track: AudioTrack) {
        val max = AudioTrack.getMaxVolume()
        try {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                for (step in 1..12) {
                    track.setVolume(max * gain(step))
                    Thread.sleep(2L)
                }
            }
        } finally {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.setVolume(max) }
        }
    }
}
