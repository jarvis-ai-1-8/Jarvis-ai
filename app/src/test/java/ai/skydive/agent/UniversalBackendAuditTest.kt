package ai.skydive.agent

import ai.skydive.agent.accessibility.UiNodeSnapshot
import ai.skydive.agent.accessibility.UiTreeSnapshot
import ai.skydive.agent.automation.ScreenVoice
import ai.skydive.agent.automation.VisibleVoiceTap
import ai.skydive.agent.core.JarvisBrainMemoryDb
import ai.skydive.agent.core.MemoryStore
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.voice.JarvisLiveAudioEngine
import ai.skydive.agent.voice.LiveMicQueue
import ai.skydive.agent.voice.NaturalVoicePipeline
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Exhaustive manual-equivalent backend audit suite covering:
 *  1. Universal zero-hardcoding named voice-tap matching (any app/contact/channel/script/typo)
 *  2. Anti-confusion & tie safety (never mis-taps similar short names or guesses between ties)
 *  3. API-only strict voice routing & robotic local TTS suppression
 *  4. Live Audio WebSocket protocol, mute queue, and heartbeat/watchdog contracts
 *  5. MemoryStore + SQLite JarvisBrainMemoryDb WAL persistence & secret blocking
 *  6. SafetyFloorAndTaintGuard strict outbound confirmation token enforcement
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UniversalBackendAuditTest {

    private fun node(
        id: String,
        label: String,
        top: Int = 400,
        bottom: Int = 520,
        clickable: Boolean = false,
        resId: String = "id/title"
    ) = UiNodeSnapshot(
        id = id,
        label = label,
        hint = "",
        className = "android.widget.TextView",
        viewIdResourceName = resId,
        leftPx = 80,
        topPx = top,
        rightPx = 960,
        bottomPx = bottom,
        normCenterX = 520f / 1080f,
        normCenterY = ((top + bottom) / 2f) / 2400f,
        clickable = clickable,
        editable = false,
        scrollable = false,
        password = false,
        focused = false,
        checked = false
    )

    private fun tree(pkg: String, vararg items: UiNodeSnapshot) =
        UiTreeSnapshot(1L, pkg, 1080, 2400, 1L, items.toList())

    @Test
    fun universalVoiceTapWorksOnArbitraryAppsWithoutHardcodedAliases() {
        val whatsapp = "com.whatsapp"
        val telegram = "org.telegram.messenger"

        // Plain Hindi/English commands across arbitrary channels & contacts
        assertEquals(ScreenVoice.Tap("techburner"), ScreenVoice.parse("TechBurner channel pe click karo", whatsapp))
        assertEquals(ScreenVoice.Tap("physics wallah"), ScreenVoice.parse("Physics Wallah channel open karo", telegram))
        assertEquals(ScreenVoice.Tap("my notes"), ScreenVoice.parse("My Notes pe tap karo", whatsapp))
        assertEquals(ScreenVoice.Tap("message book"), ScreenVoice.parse("message book karke click kar do", whatsapp))

        // Arbitrary screen titles resolved via pure linguistics (zero hardcoded lookup table!)
        val items = arrayOf(
            node("n1", "TechBurner\nYesterday • New video", top = 300, bottom = 440),
            node("n2", "Physics Wallah", top = 460, bottom = 580),
            node("n3", "My Notes", top = 600, bottom = 720),
            node("n4", "Quantum Lab", top = 740, bottom = 860),
            node("n5", "Rahul Sharma", top = 880, bottom = 1000),
            node("n6", "ChatGPT", top = 1020, bottom = 1140),
            node("n7", "YouTube Studio", top = 1160, bottom = 1280),
            node("n8", "Jarvis AI Official", top = 1300, bottom = 1420),
            node("noise", "Physics Wallah", top = 1440, bottom = 1560, resId = "id/message_text")
        )
        val snap = tree(whatsapp, *items)

        // Exact + primary-title extraction + preview exclusion
        assertEquals("n1", VisibleVoiceTap.targets(snap, "techburner", namedRow = true).single().id)
        assertEquals("n2", VisibleVoiceTap.targets(snap, "physics wallah", namedRow = true).single().id)
        // Phonetic skeleton / ASR typos (no hardcoded words!)
        assertEquals("n2", VisibleVoiceTap.targets(snap, "fiziks wallah", namedRow = true).single().id)
        assertEquals("n6", VisibleVoiceTap.targets(snap, "chat gpt", namedRow = true).single().id)
        assertEquals("n7", VisibleVoiceTap.targets(snap, "you tube", namedRow = true).single().id)
        assertEquals("n8", VisibleVoiceTap.targets(snap, "jarvis ai", namedRow = true).single().id)
        // Cross-script Hindi <-> English
        assertEquals("n5", VisibleVoiceTap.targets(snap, "राहुल", namedRow = true).single().id)
        assertEquals("n3", VisibleVoiceTap.targets(snap, "my notes", namedRow = true).single().id)
        assertEquals("n4", VisibleVoiceTap.targets(snap, "kwantum", namedRow = true).single().id)
    }

    @Test
    fun universalMatcherPreventsShortWordConfusionAndResolvesTiesSafely() {
        val r1 = node("r1", "Ravi", top = 300, bottom = 420)
        val r2 = node("r2", "Rani", top = 440, bottom = 560)
        val r3 = node("r3", "Guardian Alpha", top = 580, bottom = 700)
        val r4 = node("r4", "Alpha Updates", top = 720, bottom = 840)
        val r5 = node("r5", "Karan", top = 860, bottom = 980)
        val r6 = node("r6", "Varun", top = 1000, bottom = 1120)
        val snap = tree("com.whatsapp", r1, r2, r3, r4, r5, r6)

        // Distinct short contacts must never collide
        assertEquals(listOf(r1), VisibleVoiceTap.targets(snap, "Ravi", namedRow = true))
        assertEquals(listOf(r2), VisibleVoiceTap.targets(snap, "Rani", namedRow = true))
        assertEquals(listOf(r5), VisibleVoiceTap.targets(snap, "Karan", namedRow = true))
        assertEquals(listOf(r6), VisibleVoiceTap.targets(snap, "Varun", namedRow = true))

        // Tied rows MUST both be returned so Jarvis asks the user instead of guessing!
        assertEquals(2, VisibleVoiceTap.targets(snap, "alpha", namedRow = true).size)

        // Negations & outbound sends never trigger blind taps
        assertNull(VisibleVoiceTap.spokenName("TechBurner channel pe click mat karo"))
        assertNull(VisibleVoiceTap.spokenName("send message karo"))
    }

    @Test
    fun strictApiVoiceLockAndRoutingNeverLeakLocalTts() {
        assertTrue(NaturalVoicePipeline.isApiVoiceRoute("cartesia"))
        assertTrue(NaturalVoicePipeline.isApiVoiceRoute("gemini"))
        assertFalse(NaturalVoicePipeline.isApiVoiceRoute("offline"))
        assertEquals(
            "cartesia",
            NaturalVoicePipeline.resolveVoiceRoute(
                activePref = "auto",
                hasCartesiaKey = true,
                hasCartesiaVoice = true,
                cartesiaEnabled = true,
                hasGeminiKey = true,
                geminiTtsEnabled = true,
                hasLocalNeuralServer = false
            )
        )
        assertTrue(
            NaturalVoicePipeline.shouldSuppressLocalTts(
                activePref = "auto",
                hasCartesiaKey = false,
                cartesiaEnabled = false,
                hasGeminiKey = true,
                geminiTtsEnabled = true
            )
        )
    }

    @Test
    fun liveAudioQueueAndProtocolContractsHold() {
        val end = JarvisLiveAudioEngine.buildAudioStreamEndPacket()
        assertTrue(end.contains("audioStreamEnd"))
        assertEquals(15_000, JarvisLiveAudioEngine.HEARTBEAT_TIMEOUT_MS)
        assertEquals(7_500L, JarvisLiveAudioEngine.PING_INTERVAL_MS)

        val q = LiveMicQueue(end)
        q.offer("pcm1")
        q.offer("pcm2")
        q.endSpeech()
        assertEquals("pcm1", q.poll())
        assertEquals("pcm2", q.poll())
        assertEquals(end, q.poll())
        assertNull(q.poll())

        // Mute discards stale PCM and leaves only end marker
        q.offer("pcm3")
        q.setMuted(true)
        assertEquals(end, q.poll())
        q.offer("ignored_while_muted")
        assertNull(q.poll())
        q.close()
    }

    @Test
    fun memoryStoreAndSqliteDbPersistSafelyAndBlockSecrets() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        MemoryStore.resetForTest(ctx)
        JarvisBrainMemoryDb.resetInstanceForTest()

        val db = JarvisBrainMemoryDb.getInstance(ctx)
        assertTrue(db.writableDatabase.isWriteAheadLoggingEnabled)

        // Facts persist cleanly, secrets are strictly blocked!
        assertTrue(db.upsertFact("preference", "reply_style", "concise Hinglish", mirrorToMarkdownStore = true))
        assertFalse(db.upsertFact("security", "api_key", "AIzaSyFAKEKEY12345678901234567890"))
        assertFalse(db.upsertFact("security", "my_otp", "482910"))

        val facts = db.searchFacts(limit = 30)
        assertTrue(facts.any { it.key == "reply_style" && it.value.contains("Hinglish") })
        assertTrue(facts.none { it.key.contains("api_key") || it.key.contains("otp") })

        // Reminders round-trip cleanly
        val rid = db.scheduleReminder("Check build status", "2026-12-29", "Release audit")
        assertTrue(rid > 0L)
        val due = db.getDueRemindersForDate("2026-12-29")
        assertTrue(due.any { it.id == rid && it.taskText == "Check build status" })
        db.markRemindersDelivered(listOf(rid))
        assertTrue(db.getDueRemindersForDate("2026-12-29").none { it.id == rid })

        // Profile persistence
        db.updateUserProfile(name = "Alex", vibe = "FRIENDLY", language = "auto")
        assertEquals("Alex", db.getUserProfile().userName)

        // Safety gate requires genuine one-time human token on Send/Pay/Delete, allows safe navigation
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.ALLOW,
            SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = "TechBurner", enforceStrictHumanToken = true).decision
        )
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION,
            SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = "Send", enforceStrictHumanToken = true).decision
        )
        val token = SafetyFloorAndTaintGuard.mintHumanApprovalToken()
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.ALLOW,
            SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = "Send", humanApprovalToken = token, enforceStrictHumanToken = true).decision
        )
        // Token is strictly single-use!
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION,
            SafetyFloorAndTaintGuard.evaluateAction("tap", targetLabel = "Send", humanApprovalToken = token, enforceStrictHumanToken = true).decision
        )

        JarvisBrainMemoryDb.resetInstanceForTest()
        MemoryStore.resetForTest(ctx)
    }
}
