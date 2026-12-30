package ai.skydive.agent

import ai.skydive.agent.control.ExecutionControlGate as Gate
import ai.skydive.agent.control.ExecutionOwner
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class WindowSwitchTest {
    @Before fun reset() = Gate.resetForTest()
    @After fun cleanup() = Gate.resetForTest()

    @Test fun onlyExplicitResumeCanReleasePause() {
        assertTrue(ai.skydive.agent.voice.SmartLocalBrain.isResumePhrase("Resume DeepDive!"))
        assertTrue(ai.skydive.agent.voice.SmartLocalBrain.isResumePhrase("जारी रखो।"))
        assertFalse(ai.skydive.agent.voice.SmartLocalBrain.isResumePhrase("एक्ट मोड मत चालू करो"))
        assertFalse(ai.skydive.agent.voice.SmartLocalBrain.isResumePhrase("don't resume"))
    }

    @Test fun switchInvalidatesOnlyPreviousMcpLease() {
        val old = checkNotNull(Gate.beginRun(ExecutionOwner.MCP_TOOL))
        assertTrue(Gate.noteHumanWindowSwitch())
        assertFalse(Gate.markAttempt(old))
        assertFalse(Gate.isUserPaused())
        val voice = checkNotNull(Gate.beginRun(ExecutionOwner.VOICE_TASK))
        assertFalse(Gate.noteHumanWindowSwitch())
        assertTrue(Gate.markAttempt(voice))
        assertFalse(Gate.finishCompleted(old))
        assertTrue(Gate.finishCompleted(voice))
    }

    @Test fun idleSwitchDoesNotCreateOrClearAnExplicitPause() {
        assertFalse(Gate.noteHumanWindowSwitch())
        assertFalse(Gate.isUserPaused())
        Gate.pauseByUserTakeover(reason = "manual_stop")
        assertFalse(Gate.noteHumanWindowSwitch())
        assertNull(Gate.beginRun(ExecutionOwner.MCP_TOOL))
        assertFalse(Gate.resumeAfterUserConfirmation(false))
        assertTrue(Gate.resumeAfterUserConfirmation(true))
        assertNotNull(Gate.beginRun(ExecutionOwner.MCP_TOOL))
    }
}
