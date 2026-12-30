package ai.skydive.agent

import ai.skydive.agent.capabilities.InstantIntentRouter
import ai.skydive.agent.capabilities.SpokenNumberNormalizer
import org.junit.Assert.*
import org.junit.Test

class DeepDive36Test {
    @Test fun multilingualDialing() {
        assertEquals("9801592", SpokenNumberNormalizer.extractPhoneDigits("अठानबे 015 बानबे"))
        assertEquals("+97700111", SpokenNumberNormalizer.extractPhoneDigits("+९७७ double zero triple one"))
        assertEquals("4298", SpokenNumberNormalizer.extractPhoneDigits("forty two अन्ठान्नब्बे"))
        assertEquals("", SpokenNumberNormalizer.extractPhoneDigits("didi 123"))
        assertEquals("", SpokenNumberNormalizer.extractPhoneDigits("double"))
    }
    @Test fun systemPages() {
        assertEquals("accessibility", InstantIntentRouter.parseAction("mujhe sidhe accessibility setting par leke jao")?.target)
        assertEquals("app_info", InstantIntentRouter.parseAction("open app info")?.target)
        assertEquals("overlay", InstantIntentRouter.parseAction("overlay setting")?.target)
        assertNull(InstantIntentRouter.parseAction("do not open accessibility settings"))
        assertEquals("reels_autoscroll_stop", InstantIntentRouter.parseAction("stop reels")?.kind)
    }
}
