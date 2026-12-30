package ai.skydive.agent

import ai.skydive.agent.permissions.SkydivePermissionsState
import ai.skydive.agent.voice.JarvisLoudAudioEngine
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceEntryTest {
    @Test fun exportedLaunchDoesNotStartListening() {
        assertFalse(VoiceLaunch.consume(Intent().putExtra("ai.skydive.agent.extra.AUTO_LISTEN", true)))
        assertFalse(VoiceLaunch.consume(Intent().putExtra("ai.skydive.agent.extra.VOICE_REQUEST", "arbitrary")))
        val tile = Intent()
        VoiceLaunch.authorize(tile)
        val replay = Intent(tile)
        assertTrue(VoiceLaunch.consume(tile))
        assertFalse(VoiceLaunch.consume(replay))
    }

    @Test fun consentProgressMatchesRequiredGrants() {
        for (mask in 0 until 32) {
            val state = SkydivePermissionsState(
                microphone = mask and 1 != 0, backgroundAlert = mask and 2 != 0,
                screenControl = mask and 4 != 0, floatingHelper = mask and 8 != 0,
                allFilesAndMedia = mask and 16 != 0
            )
            val required = if (BuildConfig.ENABLE_SCREEN_CONTROL) 3 else 1
            assertEquals(required, state.coreReadyCount + state.missingCoreLabels.size)
            assertEquals(state.canContinue, state.coreReadyCount == required)
        }
    }

    @Test fun micPreRollNeverReplaysStaleFramesAfterReset() {
        for (write in 0 until 8) for (count in 1..8) {
            val first = JarvisLoudAudioEngine.preRollStart(write, count, 8)
            assertTrue(first in 0..7)
            assertEquals(write, (first + count) % 8)
        }
    }
}
