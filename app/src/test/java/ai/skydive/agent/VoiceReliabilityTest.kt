package ai.skydive.agent

import ai.skydive.agent.voice.JarvisLiveAudioEngine
import ai.skydive.agent.voice.JarvisLoudAudioEngine
import ai.skydive.agent.voice.LiveVoiceMode
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.*
import org.junit.Test

class VoiceReliabilityTest {
    @Test fun zeroPlaybackHeadCannotExtendTheLastWriteDeadline() {
        val now = 5000L
        val end = now + JarvisLoudAudioEngine.computeRemainingPlaybackMs(
            totalFramesWritten = 24_000L * 3600L, playbackHeadFrames = 0,
            queuedBytes = 9600L, trackBufferFrames = 9600L)
        assertEquals(now + 200L + 400L, end)
        val tail = JarvisLoudAudioEngine.LOUDSPEAKER_TAIL_GUARD_MS
        assertTrue(JarvisLoudAudioEngine.playbackBusy(end + tail - 1, end, tail, 0))
        repeat(100) { assertFalse(JarvisLoudAudioEngine.playbackBusy(end + tail + it, end, tail, 0)) }
        assertTrue(JarvisLoudAudioEngine.playbackBusy(end + tail, end, tail, 80))
        assertFalse(JarvisLoudAudioEngine.playbackBusy(1, 0, tail, 0))
    }

    @Test fun onsetHangoverAndServerVadAgree() {
        assertEquals(220.0, JarvisLoudAudioEngine.speechThreshold(80.0), 0.01)
        assertEquals(440.0, JarvisLoudAudioEngine.speechThreshold(200.0), 0.01)
        assertEquals(40, JarvisLoudAudioEngine.SPEECH_ONSET_FRAMES * 20)
        assertEquals(280, JarvisLoudAudioEngine.HANGOVER_FRAMES * 20)
        val packet = JarvisLiveAudioEngine.buildLiveSetupJson("test-live", "", "Kore",
            LiveVoiceMode.GEMINI_NATIVE_AUDIO, JsonArray(emptyList()))
        assertTrue(packet.contains("START_SENSITIVITY_HIGH"))
        assertTrue(packet.contains("\"silenceDurationMs\":280"))
        assertEquals(15000, JarvisLiveAudioEngine.HEARTBEAT_TIMEOUT_MS)
        assertTrue(JarvisLiveAudioEngine.PING_INTERVAL_MS < JarvisLiveAudioEngine.HEARTBEAT_TIMEOUT_MS)
    }
}
