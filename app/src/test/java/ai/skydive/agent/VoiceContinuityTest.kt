package ai.skydive.agent

import ai.skydive.agent.voice.CloudVoiceGate
import ai.skydive.agent.voice.LaunchWindow
import ai.skydive.agent.voice.VoiceDrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceContinuityTest {
    @Test fun drainRequiresBothBuffersAndTail() {
        assertFalse(VoiceDrain.canDrain(64, 24_000, 24_000, true))
        assertFalse(VoiceDrain.canDrain(0, 24_000, 14_400, true))
        assertFalse(VoiceDrain.canDrain(0, 24_000, 24_000, false))
        assertTrue(VoiceDrain.canDrain(0, 24_000, 24_000, true))
        assertTrue(VoiceDrain.canDrain(0, 0, 0, true))
    }

    @Test fun cosineIsMonotoneAndSmoothAtTheEndpoints() {
        val gains = (0..12).map(VoiceDrain::gain)
        assertEquals(1f, gains.first(), 0.0001f)
        assertEquals(0.5f, gains[6], 0.0001f)
        assertEquals(0f, gains.last(), 0.0001f)
        assertTrue(gains.zipWithNext().all { (a, b) -> a > b })
        assertTrue(gains[0] - gains[1] < gains[5] - gains[6])
    }

    @Test fun launchProtectionExpiresAndRespectsConfirmedSpeech() {
        val window = LaunchWindow()
        assertFalse(window.suppressAt(0))
        window.armAt(100)
        assertTrue(window.suppressAt(2299))
        assertFalse(window.suppressAt(2300))
        window.armAt(3000)
        window.confirmAt(3200)
        assertFalse(window.suppressAt(3201))
        assertTrue(window.suppressAt(3700))
        window.armAt(4000)
        assertTrue(window.suppressAt(6100))
    }

    @Test fun localSpeechWaitsForEveryCloudOwner() {
        val gate = CloudVoiceGate()
        val live = Any()
        val cartesia = Any()
        assertTrue(gate.allowsLocal())
        gate.claim(live)
        assertFalse(gate.allowsLocal())
        gate.claim(cartesia)
        gate.release(live)
        gate.release(live)
        assertFalse(gate.allowsLocal())
        gate.release(cartesia)
        assertTrue(gate.allowsLocal())
    }
}
