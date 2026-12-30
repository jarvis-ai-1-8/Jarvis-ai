package ai.skydive.agent

import ai.skydive.agent.brain.ContinuationReason
import ai.skydive.agent.brain.ContinuousTaskEngine
import ai.skydive.agent.brain.ContinuousTaskSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuousTaskTest {

    @Test
    fun detectsLongFormAndStartToFinishRequestsInEnglishHindiHinglish() {
        assertTrue(ContinuousTaskEngine.isLongTaskRequest("ye book poori explain karo"))
        assertTrue(ContinuousTaskEngine.isLongTaskRequest("mere ko ye book shuru se leke end tak bina ruke explain karo"))
        assertTrue(ContinuousTaskEngine.isLongTaskRequest("shuru se last tak samjhao"))
        assertTrue(ContinuousTaskEngine.isLongTaskRequest("Explain the entire book from start to finish"))
        assertTrue(ContinuousTaskEngine.isLongTaskRequest("Read the whole PDF chapter by chapter"))
        assertTrue(ContinuousTaskEngine.isLongTaskRequest("पूरी किताब शुरू से अंत तक बिना रुके समझाओ"))
        assertTrue(ContinuousTaskEngine.isLongTaskRequest("Don't stop, keep explaining"))

        // Brief / unrelated / stop requests must NOT trigger continuous mode
        assertFalse(ContinuousTaskEngine.isLongTaskRequest("Summarize this book in 2 lines"))
        assertFalse(ContinuousTaskEngine.isLongTaskRequest("Give me a short summary"))
        assertFalse(ContinuousTaskEngine.isLongTaskRequest("What time is it?"))
        assertFalse(ContinuousTaskEngine.isLongTaskRequest("Documents pe click karo"))
        assertFalse(ContinuousTaskEngine.isLongTaskRequest("stop"))
        assertFalse(ContinuousTaskEngine.isLongTaskRequest("ruko bas karo"))
    }

    @Test
    fun stopDetectionIgnoresDoNotStopPhrases() {
        assertFalse(ContinuousTaskEngine.isStopOrCancelRequest("bina ruke explain karo"))
        assertFalse(ContinuousTaskEngine.isStopOrCancelRequest("don't stop keep going"))
        assertFalse(ContinuousTaskEngine.isStopOrCancelRequest("without stopping"))
        assertFalse(ContinuousTaskEngine.isStopOrCancelRequest("बिना रुके समझाओ"))

        assertTrue(ContinuousTaskEngine.isStopOrCancelRequest("stop"))
        assertTrue(ContinuousTaskEngine.isStopOrCancelRequest("ruko"))
        assertTrue(ContinuousTaskEngine.isStopOrCancelRequest("bas karo"))
        assertTrue(ContinuousTaskEngine.isStopOrCancelRequest("band karo"))
        assertTrue(ContinuousTaskEngine.isStopOrCancelRequest("रुको"))
    }

    @Test
    fun resumeDetectionMatchesContinueIntents() {
        assertTrue(ContinuousTaskEngine.isResumeRequest("continue"))
        assertTrue(ContinuousTaskEngine.isResumeRequest("aage badho"))
        assertTrue(ContinuousTaskEngine.isResumeRequest("jaari rakho"))
        assertTrue(ContinuousTaskEngine.isResumeRequest("keep going"))
        assertTrue(ContinuousTaskEngine.isResumeRequest("आगे बताओ"))
        assertFalse(ContinuousTaskEngine.isResumeRequest("stop"))
        assertFalse(ContinuousTaskEngine.isResumeRequest("open Instagram"))
    }

    @Test
    fun markerStreamFilterStripsSplitCompletionTokenWithoutDroppingNormalBrackets() {
        val filter = ContinuousTaskEngine.MarkerStreamFilter()
        val c1 = filter.feed("Hello [world]. Chapter 1 ends. [TASK_")
        val c2 = filter.feed("COMPLETE]")
        val c3 = filter.flush()
        assertEquals("Hello [world]. Chapter 1 ends. ", c1 + c2 + c3)
        assertTrue(filter.completed)

        val filter2 = ContinuousTaskEngine.MarkerStreamFilter()
        val a = filter2.feed("Item [1] and [2] are key.")
        val b = filter2.flush()
        assertEquals("Item [1] and [2] are key.", a + b)
        assertFalse(filter2.completed)
    }

    @Test
    fun naturalCompletionMatchesFullWorkClosingOnly() {
        assertTrue(ContinuousTaskEngine.looksLikeNaturalTaskComplete("That completes the full explanation from start to finish."))
        assertTrue(ContinuousTaskEngine.looksLikeNaturalTaskComplete("Yeh thi poori book ki explanation, shuru se end tak khatam ho gayi."))
        assertTrue(ContinuousTaskEngine.looksLikeNaturalTaskComplete("पूरी किताब की व्याख्या यहाँ समाप्त होती है।"))

        assertFalse(ContinuousTaskEngine.looksLikeNaturalTaskComplete("That finishes chapter one, now let's move to chapter two."))
        assertFalse(ContinuousTaskEngine.looksLikeNaturalTaskComplete("Here is a quick note on discipline."))
    }

    @Test
    fun sessionAutoContinuesTrimsOverlapResumesAfterPauseAndHonorsCap() {
        val session = ContinuousTaskSession(defaultMaxContinuations = 3)
        session.start("ye book poori explain karo")
        assertTrue(session.isActive())

        val first = session.recordEmitted("Chapter one teaches how small daily habits compound into big results.")
        assertTrue(first.contains("small daily habits"))
        assertTrue(session.shouldAutoContinue(finishReason = "MAX_TOKENS", sawCompletionMarker = false, truncatedByLimit = true))

        val part1 = session.consumeContinuation(ContinuationReason.MAX_TOKENS)
        assertEquals(1, part1)
        val prompt1 = session.buildContinuationPrompt(ContinuationReason.MAX_TOKENS)
        assertTrue(prompt1.contains("small daily habits compound into big results."))
        assertTrue(prompt1.contains("Do NOT restart"))

        // Duplicate leading tail from continuation must be trimmed cleanly
        val deduped = session.recordEmitted("small daily habits compound into big results. Chapter two covers focus.")
        assertEquals("Chapter two covers focus.", deduped)

        // Pause preserves resume state; resume restores active status
        session.pause("user_interrupted")
        assertFalse(session.isActive())
        assertTrue(session.canResume())
        assertEquals("ye book poori explain karo", session.resume())
        assertTrue(session.isActive())

        // Reconnect continuation works seamlessly
        assertNotNull(session.consumeContinuation(ContinuationReason.RECONNECT))
        assertNotNull(session.consumeContinuation(ContinuationReason.TURN_BOUNDARY))
        // Cap of 3 prevents infinite runaway loops
        assertNull(session.consumeContinuation(ContinuationReason.TURN_BOUNDARY))
        assertFalse(session.isActive())

        // Completion marker closes a fresh session cleanly
        session.start("explain full book")
        val finalClean = session.recordEmitted("The conclusion wraps up every principle. [TASK_COMPLETE]")
        assertEquals("The conclusion wraps up every principle.", finalClean)
        assertTrue(session.snapshot().completed)
        assertFalse(session.isActive())
        assertFalse(session.shouldAutoContinue("STOP", sawCompletionMarker = true))
    }

    @Test
    fun cancelPreventsResumeUntilNewTaskStarts() {
        val session = ContinuousTaskSession()
        session.start("explain entire guide")
        session.cancel("new_turn")
        assertFalse(session.isActive())
        assertFalse(session.canResume())
        assertNull(session.resume())
    }
}
