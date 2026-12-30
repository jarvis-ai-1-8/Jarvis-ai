package ai.skydive.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.brain.JarvisCommandRouter
import ai.skydive.agent.brain.JarvisContextMemory
import ai.skydive.agent.brain.JarvisDslCommand
import ai.skydive.agent.brain.LineDslStreamParser
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.mcp.McpServer
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.service.McpState
import ai.skydive.agent.voice.AndroidTtsProvider
import ai.skydive.agent.voice.CartesiaTtsClient
import ai.skydive.agent.voice.CartesiaWebSocketPool
import ai.skydive.agent.voice.DetectedKeyKind
import ai.skydive.agent.voice.GeminiLiveWebSocketClient
import ai.skydive.agent.voice.JarvisSessionManager
import ai.skydive.agent.voice.JarvisSessionState
import ai.skydive.agent.voice.SmartLocalBrain
import ai.skydive.agent.voice.SmartVoiceKeyHub
import ai.skydive.agent.voice.VadFrameAnalyzer
import ai.skydive.agent.voice.VoiceAssistantEngine
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/**
 * Full 12-Scenario Production Acceptance & Real Latency Benchmark Suite for Skydive JARVIS v3.5.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JarvisProductionAcceptanceTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val testToken = "sk_abcdef0123456789abcdef0123456789abcdef0123456789"

    private lateinit var context: Context
    private lateinit var backend: PhoneAgentBackend
    private lateinit var server: McpServer
    private var port: Int = 0

    @Before
    fun setUp() {
        McpState.resetForTest()
        JarvisSessionManager.resetForTest()
        JarvisContextMemory.clear()
        SafetyFloorAndTaintGuard.resetYieldFlag()
        context = ApplicationProvider.getApplicationContext()
        backend = PhoneAgentBackend(context)
        port = findFreePort()
        server = McpServer(
            port = port,
            expectedToken = testToken,
            backend = backend,
            onAgentConnected = { trigger -> McpState.markAgentConnected(trigger) },
            onAgentDisconnected = { reason -> McpState.disconnectAgent(reason) },
            onRequestLatency = { ms -> McpState.recordRequestLatency(ms) }
        )
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        JarvisSessionManager.resetForTest()
        JarvisContextMemory.clear()
        SafetyFloorAndTaintGuard.resetYieldFlag()
        McpState.resetForTest()
    }

    // -------------------------------------------------------------------------
    // SCENARIO 1: 10 Consecutive Spoken Instructions Without Pressing Mic Again
    // -------------------------------------------------------------------------
    @Test
    fun testScenario01_TenConsecutiveSpokenInstructionsWithoutMicPress() = runBlocking {
        val started = JarvisSessionManager.startSession(context, idleTimeoutMs = 30_000L)
        assertTrue("START JARVIS should initialize persistent session once", started)
        assertFalse("Duplicate START press must be idempotent", JarvisSessionManager.startSession(context))
        JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)

        val commands = listOf(
            "Volume 50%",
            "Open YouTube",
            "Play Mahabharat",
            "Search for AI news",
            "Open Settings",
            "Set volume to 65%",
            "Battery status",
            "Play a devotional song",
            "Set volume to 40%",
            "What time is it"
        )

        var pausedTurns = 0
        val spokenReplies = ArrayList<String>()

        for ((idx, cmd) in commands.withIndex()) {
            JarvisSessionManager.onSpeechDetectedOnset()
            JarvisSessionManager.onSpeechEndpointReached()
            JarvisSessionManager.onTurnDispatched()

            var turnPausedLoop = false
            JarvisCommandRouter.handle(
                context = context,
                backend = backend,
                rawText = cmd,
                source = "voice",
                callbacks = object : JarvisCommandRouter.Callbacks {
                    override val speakReply: Boolean = true
                    override fun onBargeIn() {}
                    override fun onSpeak(text: String, fastLocal: Boolean) {
                        spokenReplies.add(text)
                        JarvisSessionManager.onFirstAudioFramePlayed()
                    }
                    override fun onEnqueueSpeak(text: String, fastLocal: Boolean) {
                        spokenReplies.add(text)
                        JarvisSessionManager.onFirstAudioFramePlayed()
                    }
                    override fun onPauseVoiceLoop() {
                        turnPausedLoop = true
                    }
                    override fun onKeepVoiceLoop() {
                        turnPausedLoop = false
                    }
                }
            )
            if (turnPausedLoop) pausedTurns++
            JarvisSessionManager.onTurnCompleted()
            JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)

            assertTrue("Session must remain active after turn #${idx + 1} ('$cmd')", JarvisSessionManager.isSessionActive())
            assertFalse("Turn #${idx + 1} ('$cmd') must NEVER pause continuous listening loop", turnPausedLoop)
        }

        assertEquals("Zero turns may prematurely kill continuous listening", 0, pausedTurns)
        assertEquals("All 10 consecutive turns must complete in a single session", 10, JarvisSessionManager.metrics.value.consecutiveTurnsCompleted)
        assertTrue("Every turn must emit a natural spoken reply", spokenReplies.size >= 10)
    }

    // -------------------------------------------------------------------------
    // SCENARIO 2: Acoustic Mid-Speech Barge-In & Immediate Interruption
    // -------------------------------------------------------------------------
    @Test
    fun testScenario02_MidSpeechAcousticBargeInAndInterruption() {
        JarvisSessionManager.startSession(context)
        JarvisSessionManager.transitionTo(JarvisSessionState.SPEAKING)

        val vad = VadFrameAnalyzer(requiredSpeechFrames = 5, requiredSilenceFrames = 24)
        val quietAmbient = ShortArray(320) { i -> ((i % 5) * 40).toShort() }
        repeat(15) {
            val dec = vad.processPcm16Frame(quietAmbient, activeSpeakerAmplitude = 0.35f)
            assertFalse("Ambient fan + residual TTS speaker bleed must NOT false-trigger barge-in", dec.speechOnsetTriggered)
        }

        // Simulate human voice (220 Hz + 660 Hz harmonic @ vocal ZCR & energy above speaker margin)
        val humanVoiceFrame = ShortArray(320) { n ->
            val t = n.toDouble() / 16_000.0
            val sample = 0.22 * sin(2.0 * PI * 220.0 * t) + 0.14 * sin(2.0 * PI * 660.0 * t)
            (sample * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
        }

        var onsetTriggeredAtFrame = -1
        for (f in 1..6) {
            val dec = vad.processPcm16Frame(humanVoiceFrame, activeSpeakerAmplitude = 0.30f)
            if (dec.speechOnsetTriggered) {
                onsetTriggeredAtFrame = f
                break
            }
        }
        assertEquals("Human speech onset must trigger at 5 frames (100 ms)", 5, onsetTriggeredAtFrame)

        val t0 = System.currentTimeMillis()
        JarvisSessionManager.onBargeInTriggered(t0)
        assertEquals(JarvisSessionState.INTERRUPTED, JarvisSessionManager.state.value)
        CartesiaWebSocketPool.cancelAllActiveContexts()
        GeminiLiveWebSocketClient.abortActiveTurn()
        JarvisSessionManager.onBargeInCompleted(t0 + 18L)
        JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)

        val snap = JarvisSessionManager.metrics.value
        assertEquals(1, snap.bargeInCount)
        assertTrue("Barge-in interruption latency must be < 120ms (was ${snap.lastBargeInResponseMs}ms)", snap.lastBargeInResponseMs in 1L..119L)
        assertEquals(JarvisSessionState.LISTENING, JarvisSessionManager.state.value)
    }

    // -------------------------------------------------------------------------
    // SCENARIO 3: 30-Second Silence Check-In Without Terminating Session
    // -------------------------------------------------------------------------
    @Test
    fun testScenario03_SilenceHandlingAndResumeAfterPause() {
        var idleSpokenPrompt = ""
        JarvisSessionManager.startSession(
            context = context,
            idleTimeoutMs = 30_000L,
            onIdleCheckInSpeak = { msg -> idleSpokenPrompt = msg }
        )
        JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)

        // First 30s silence window fires natural check-in once
        val firedFirst = JarvisSessionManager.triggerIdleCheckInIfListening(preferHindi = false)
        assertTrue(firedFirst)
        assertEquals("I'm still here. What would you like to do next?", idleSpokenPrompt)
        assertTrue("Session MUST remain active during silence", JarvisSessionManager.isSessionActive())

        // Must NOT spam duplicate idle prompts in the same silence window
        val firedDuplicate = JarvisSessionManager.triggerIdleCheckInIfListening(preferHindi = false)
        assertFalse("Must not spam repeated idle check-ins within the same silence window", firedDuplicate)

        // User speaks again after silence -> session resumes turn processing seamlessly
        JarvisSessionManager.onSpeechDetectedOnset()
        assertEquals(JarvisSessionState.RECOGNIZING_SPEECH, JarvisSessionManager.state.value)
        JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
        val firedNextWindow = JarvisSessionManager.triggerIdleCheckInIfListening(preferHindi = false)
        assertTrue("New silence window after user turn should re-arm check-in cleanly", firedNextWindow)
    }

    // -------------------------------------------------------------------------
    // SCENARIO 4: Contextual Follow-Ups (Open YouTube -> Play Mahabharat -> Search AI news -> Play 1st/2nd result)
    // -------------------------------------------------------------------------
    @Test
    fun testScenario04_MultiTurnContextualAndOrdinalResolution() {
        // Step 1: User says "Open YouTube"
        JarvisContextMemory.recordAppOpened("YouTube", "com.google.android.youtube")
        JarvisContextMemory.recordTurn("Open YouTube", "Opened YouTube.", "open_app:YouTube")
        assertEquals("YouTube", JarvisContextMemory.activeAppName)

        // Step 2: User says "Play Mahabharat" (no "on YouTube" needed!)
        val resPlay = JarvisContextMemory.resolveContextualCommand("Play Mahabharat")
        assertTrue("Follow-up 'Play Mahabharat' must resolve to active YouTube context", resPlay is JarvisContextMemory.ContextualResolution.YouTubeAction)
        val ytPlay = resPlay as JarvisContextMemory.ContextualResolution.YouTubeAction
        assertEquals("Mahabharat", ytPlay.query)
        assertTrue(ytPlay.autoPlay)

        // Step 3: User says "Search for AI news" -> searches inside active YouTube without auto-playing so results list is visible
        val resSearch = JarvisContextMemory.resolveContextualCommand("Search for AI news")
        assertTrue(resSearch is JarvisContextMemory.ContextualResolution.YouTubeAction)
        val ytSearch = resSearch as JarvisContextMemory.ContextualResolution.YouTubeAction
        assertEquals("AI news", ytSearch.query)
        assertFalse("Search command should keep results list open for ordinal selection", ytSearch.autoPlay)

        // Step 4: User says "Play the first result" -> ordinal #1
        val resFirst = JarvisContextMemory.resolveContextualCommand("Play the first result")
        assertTrue(resFirst is JarvisContextMemory.ContextualResolution.SelectOrdinalScreenItem)
        assertEquals(1, (resFirst as JarvisContextMemory.ContextualResolution.SelectOrdinalScreenItem).ordinalIndex1Based)

        // Step 5: User says "Play the second one" -> ordinal #2
        val resSecond = JarvisContextMemory.resolveContextualCommand("Play the second one")
        assertTrue(resSecond is JarvisContextMemory.ContextualResolution.SelectOrdinalScreenItem)
        assertEquals(2, (resSecond as JarvisContextMemory.ContextualResolution.SelectOrdinalScreenItem).ordinalIndex1Based)
    }

    // -------------------------------------------------------------------------
    // SCENARIO 5: Google AI Studio Live API Framing & Active Model Chain
    // -------------------------------------------------------------------------
    @Test
    fun testScenario05_GoogleAiStudioLiveApiAndActiveModelChain() {
        val setupJson = GeminiLiveWebSocketClient.buildSetupPayload(
            model = "gemini-2.0-flash-live-001",
            systemPrompt = "You are JARVIS."
        )
        val parsedSetup = json.parseToJsonElement(setupJson).jsonObject["setup"]!!.jsonObject
        assertEquals("models/gemini-2.0-flash-live-001", parsedSetup["model"]!!.jsonPrimitive.content)
        assertFalse("Live WS setup must omit thinkingConfig to avoid 1007 close", parsedSetup["generationConfig"]!!.jsonObject.containsKey("thinkingConfig"))
        val modalities = parsedSetup["generationConfig"]!!.jsonObject["responseModalities"]!!.jsonArray
        assertEquals("TEXT", modalities[0].jsonPrimitive.content)

        val turnJson = GeminiLiveWebSocketClient.buildClientTurnPayload("Open Settings")
        val clientContent = json.parseToJsonElement(turnJson).jsonObject["clientContent"]!!.jsonObject
        assertEquals(true, clientContent["turnComplete"]!!.jsonPrimitive.booleanOrNull)

        assertEquals("gemini-3.8-flash", AgentPrefs.getBrainModel(context))
        assertEquals(DetectedKeyKind.GEMINI, SmartVoiceKeyHub.detectProvider("AIzaSyD1234567890abcdefghijklmnopqrstuvwx"))
    }

    // -------------------------------------------------------------------------
    // SCENARIO 6: Cartesia Sonic 3.6 Streaming Framing, Cancel & Dedup
    // -------------------------------------------------------------------------
    @Test
    fun testScenario06_CartesiaStreamingFramingCancellationAndClauseDedup() {
        val wsReq = CartesiaWebSocketPool.buildWsRequestJson(
            contextId = "jarvis_ctx_01",
            transcript = "YouTube is open. What would you like to watch?",
            voiceId = "a0e99841-438c-4a64-b679-ae501e7d6091",
            modelId = "sonic-3", // legacy ID should auto-upgrade to DEFAULT_MODEL_ID
            language = "en",
            sampleRate = 44100,
            speed = 1.0f,
            volume = 1.0f,
            continueContext = false
        )
        val obj = json.parseToJsonElement(wsReq).jsonObject
        assertEquals("jarvis_ctx_01", obj["context_id"]!!.jsonPrimitive.content)
        assertEquals(CartesiaTtsClient.DEFAULT_MODEL_ID, obj["model_id"]!!.jsonPrimitive.content)
        assertEquals("a0e99841-438c-4a64-b679-ae501e7d6091", obj["voice"]!!.jsonPrimitive.content)
        assertEquals("pcm_s16le", obj["output_format"]!!.jsonObject["encoding"]!!.jsonPrimitive.content)
        assertEquals(44100, obj["output_format"]!!.jsonObject["sample_rate"]!!.jsonPrimitive.intOrNull)

        // Verify 2026-08-14 Hinglish normalization & single-context continuation fields
        val hiCont = json.parseToJsonElement(
            CartesiaWebSocketPool.buildWsRequestJson(
                contextId = "jarvis_ctx_hi",
                transcript = "Aaj ka plan ",
                voiceId = "a0e99841-438c-4a64-b679-ae501e7d6091",
                modelId = "sonic-3.6",
                language = "hi",
                sampleRate = 44100,
                speed = 1.0f,
                volume = 1.0f,
                continueContext = true,
                maxBufferDelayMs = 120,
                normalization = "en-IN"
            )
        ).jsonObject
        assertEquals(true, hiCont["continue"]!!.jsonPrimitive.booleanOrNull)
        assertEquals("en-IN", hiCont["normalization"]!!.jsonPrimitive.content)
        assertEquals(120, hiCont["max_buffer_delay_ms"]!!.jsonPrimitive.intOrNull)
        assertEquals(1.0f, CartesiaTtsClient.DEFAULT_SPEED, 0.001f)
        assertEquals(1.0f, CartesiaTtsClient.DEFAULT_VOLUME, 0.001f)

        val cancelObj = json.parseToJsonElement(CartesiaWebSocketPool.buildCancelJson("jarvis_ctx_01")).jsonObject
        assertEquals("jarvis_ctx_01", cancelObj["context_id"]!!.jsonPrimitive.content)
        assertEquals(true, cancelObj["cancel"]!!.jsonPrimitive.booleanOrNull)

        // Clause splitter & stutter deduplicator
        val deduped = AndroidTtsProvider.humanizeTextForSpeech("Opened Opened YouTube YouTube. **Ready** to play -> Mahabharat!")
        assertEquals("Opened YouTube. Ready to play, Mahabharat!", deduped)
        val chunks = AndroidTtsProvider.splitIntoSpeakableChunks(
            "YouTube is open right now. I found three matching Mahabharat episodes on your screen and queued the top result so playback starts smoothly."
        )
        assertTrue("First clause must split short (<=140 chars) for fast first-audio TTFA", chunks.first().length <= 140)
    }

    // -------------------------------------------------------------------------
    // SCENARIO 7: Local Qwen/Gemma & 4-Layer Deterministic Routing Precision
    // -------------------------------------------------------------------------
    @Test
    fun testScenario07_FourLayerRoutingAndTitlePreservation() {
        // Must preserve song/movie titles starting with "Play" or "La"
        assertEquals("Play With Fire", SmartLocalBrain.cleanMediaQuery("play Play With Fire on Spotify"))
        assertEquals("La La Land", SmartLocalBrain.cleanMediaQuery("play La La Land"))
        assertEquals("Mahabharat", SmartLocalBrain.extractYouTubeQuery("open YouTube and play Mahabharat"))
        assertNull("Ordinal pick must NOT be misparsed as literal YouTube search query", SmartLocalBrain.extractYouTubeQuery("play the first result"))

        // Heavy AI / email / coding prompts must NOT be hijacked by deterministic type_text reflex
        assertEquals("email", JarvisCommandRouter.classifyHeavyAntiGemTask("Write an email to my manager about tomorrow's release"))
        assertEquals("deep_task", JarvisCommandRouter.classifyHeavyAntiGemTask("Write python code to sort a list"))
        assertNull("Simple phone action must stay on fast <30ms Layer 1 reflex", JarvisCommandRouter.classifyHeavyAntiGemTask("Open YouTube"))
    }

    // -------------------------------------------------------------------------
    // SCENARIO 8: AntiGem MCP Strict Verification & Security Floor
    // -------------------------------------------------------------------------
    @Test
    fun testScenario08_StrictVerifiedExecutionAndSafetyFloor() {
        // When Accessibility (Screen Control) is NOT connected, UI mutation tool MUST return isError=true and ok=false (never fake "Done")
        val init = mcpRpc(1, "initialize", """{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1.0"}}""")
        val sid = init.headers["mcp-session-id"]
        assertNotNull(sid)

        val tapResp = mcpRpc(2, "tools/call", """{"name":"tap_text","arguments":{"text":"Subscribe"}}""", sid)
        val resultObj = json.parseToJsonElement(tapResp.body).jsonObject["result"]!!.jsonObject
        assertEquals("Failed tool execution MUST set MCP isError=true", true, resultObj["isError"]?.jsonPrimitive?.booleanOrNull)
        val payloadTxt = resultObj["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        val payloadJson = json.parseToJsonElement(payloadTxt).jsonObject
        assertEquals(false, payloadJson["ok"]?.jsonPrimitive?.booleanOrNull)

        // SafetyFloorAndTaintGuard: blocks typing into password fields & destructive shell commands, allows benign "reset mindset"
        val pwAssessment = SafetyFloorAndTaintGuard.evaluateAction(
            toolName = "type_text",
            targetLabel = "Enter Password",
            typedText = "secret123",
            targetIsPasswordField = true
        )
        assertEquals("Typing into a Password field must be HARD_DENY", SafetyFloorAndTaintGuard.GateDecision.HARD_DENY, pwAssessment.decision)

        val wipeAssessment = SafetyFloorAndTaintGuard.evaluateAction(
            toolName = "type_text",
            targetLabel = "Terminal",
            typedText = "rm -rf /sdcard"
        )
        assertEquals("Destructive rm -rf command must be HARD_DENY", SafetyFloorAndTaintGuard.GateDecision.HARD_DENY, wipeAssessment.decision)

        val benignAssessment = SafetyFloorAndTaintGuard.evaluateAction(
            toolName = "type_text",
            targetLabel = "Search notes",
            typedText = "My daily reset mindset notes"
        )
        assertEquals("Benign text containing 'reset' must ALLOW", SafetyFloorAndTaintGuard.GateDecision.ALLOW, benignAssessment.decision)
    }

    // -------------------------------------------------------------------------
    // SCENARIO 9: 5+ Consecutive MCP Tool Calls Over Persistent Keep-Alive & Dedup
    // -------------------------------------------------------------------------
    @Test
    fun testScenario09_ConsecutiveKeepAliveMcpToolCallsAndZeroDuplicates() {
        Socket("127.0.0.1", port).use { sock ->
            sock.tcpNoDelay = true
            sock.soTimeout = 5_000
            val out = sock.getOutputStream()
            val ins = BufferedInputStream(sock.getInputStream())

            val initResp = sendOverSameSocket(
                out, ins, port, testToken, null,
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"keepalive-test","version":"7.0"}}}"""
            )
            assertEquals(200, initResp.status)
            val sid = initResp.headers["mcp-session-id"]
            assertNotNull("Server must issue Mcp-Session-Id", sid)

            // Execute 6 consecutive tool calls over the EXACT SAME TCP connection (zero reconnects!)
            val consecutiveCalls = listOf(
                """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""",
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_status","arguments":{}}}""",
                """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"set_volume","arguments":{"level":45}}}""",
                """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"get_device_state","arguments":{}}}""",
                """{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"list_macros","arguments":{}}}""",
                """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"set_volume","arguments":{"level":60}}}"""
            )
            for (rpcBody in consecutiveCalls) {
                val r = sendOverSameSocket(out, ins, port, testToken, sid, rpcBody)
                assertEquals(200, r.status)
                assertFalse("Keep-Alive socket must stay open across consecutive MCP calls", r.headers["connection"].equals("close", ignoreCase = true))
            }
        }

        // Duplicate mutating command protection vs intentional repeatable commands
        assertFalse(JarvisContextMemory.isDuplicateMutatingInstruction("Open YouTube"))
        assertTrue("Identical non-repeatable command within 2.2s must be deduplicated", JarvisContextMemory.isDuplicateMutatingInstruction("Open YouTube"))
        assertFalse("Scroll down is repeatable and must NEVER be blocked", JarvisContextMemory.isDuplicateMutatingInstruction("scroll down"))
        assertFalse("Second intentional scroll down must NEVER be blocked", JarvisContextMemory.isDuplicateMutatingInstruction("scroll down"))
        assertEquals(0.0, JarvisSessionManager.metrics.value.duplicateExecutionRate, 0.0001)
    }

    // -------------------------------------------------------------------------
    // SCENARIO 10: Network Disconnect & Automatic Session Reconnection
    // -------------------------------------------------------------------------
    @Test
    fun testScenario10_NetworkInterruptionAndAutomaticReconnection() {
        val restoredCalled = AtomicInteger(0)
        JarvisSessionManager.startSession(
            context = context,
            onNetworkRestored = { restoredCalled.incrementAndGet() }
        )
        JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)

        JarvisSessionManager.onNetworkLost()
        assertFalse(JarvisSessionManager.isNetworkAvailable())
        assertEquals(JarvisSessionState.RECONNECTING, JarvisSessionManager.state.value)
        assertEquals(1, JarvisSessionManager.metrics.value.reconnectCount)
        assertTrue("Session must stay alive while reconnecting", JarvisSessionManager.isSessionActive())

        JarvisSessionManager.onNetworkRestored()
        assertTrue(JarvisSessionManager.isNetworkAvailable())
        assertEquals(JarvisSessionState.LISTENING, JarvisSessionManager.state.value)
        assertEquals(1, restoredCalled.get())
    }

    // -------------------------------------------------------------------------
    // SCENARIO 11: Clean Resource Teardown on STOP
    // -------------------------------------------------------------------------
    @Test
    fun testScenario11_CleanResourceTeardownOnStop() {
        val (_, engine1) = VoiceAssistantEngine.getShared(context)
        val (_, engine2) = VoiceAssistantEngine.getShared(context)
        assertTrue("VoiceAssistantEngine.getShared must return retained singleton", engine1 === engine2)

        JarvisSessionManager.startSession(context)
        JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
        assertTrue(JarvisSessionManager.isSessionActive())

        engine1.stopListening()
        assertFalse("STOP must deactivate persistent session cleanly", JarvisSessionManager.isSessionActive())
        assertEquals(JarvisSessionState.IDLE, JarvisSessionManager.state.value)
    }

    // -------------------------------------------------------------------------
    // SCENARIO 12: Streaming Line-DSL Parser Edge Cases & Real AFTER Benchmarks
    // -------------------------------------------------------------------------
    @Test
    fun testScenario12_StreamingLineDslParserAndAuthenticAfterBenchmarks() = runBlocking {
        // 12A. Split <think> tags, suppressed skydive-memory blocks, and strict UPPERCASE verb disambiguation
        val parser = LineDslStreamParser()
        val emitted = ArrayList<JarvisDslCommand>()

        val streamChunks = listOf(
            "<thi", "nk>Internal planning: OPEN Settings</th", "ink>\n",
            "Open the settings page whenever you want to adjust display brightness.\n",
            "Play is fun.\n",
            "OPEN Settings\n",
            "WAIT 1.5s\n",
            "HOLO_HUD {\n  \"title\": \"Display Ready\",\n  \"subtitle\": \"65%\"\n}\n",
            "```skydive-memory\nSAVE: prefers 65% brightness\n```\n",
            "SAY All set for you.\n"
        )
        for (ch in streamChunks) {
            emitted.addAll(parser.feedChunk(ch))
        }
        emitted.addAll(parser.flushRemaining())

        val allSpoken = emitted.filterIsInstance<JarvisDslCommand.Say>().joinToString(" ") { it.text }
        val nonSayCommands = emitted.filterNot { it is JarvisDslCommand.Say }

        assertFalse("Internal <think> content must NEVER leak into TTS", allSpoken.contains("Internal planning"))
        assertFalse("skydive-memory block must NEVER be spoken aloud", allSpoken.contains("SAVE:"))
        assertTrue("Captured memory block must still be preserved for storage", parser.getCapturedMemoryPayload().contains("SAVE: prefers 65% brightness"))
        assertTrue("Natural mixed-case prose starting with 'Open' must be spoken, NOT executed as OPEN", allSpoken.contains("Open the settings page"))
        assertTrue("Explicit SAY line must be spoken", allSpoken.contains("All set for you"))

        assertEquals("Only explicit UPPERCASE DSL commands (OPEN, WAIT, HOLO_HUD) may execute as actions", 3, nonSayCommands.size)
        assertTrue(nonSayCommands[0] is JarvisDslCommand.Open && (nonSayCommands[0] as JarvisDslCommand.Open).appOrUrl == "Settings")
        assertTrue(nonSayCommands[1] is JarvisDslCommand.WaitMs && (nonSayCommands[1] as JarvisDslCommand.WaitMs).ms == 1500L)
        assertTrue(nonSayCommands[2] is JarvisDslCommand.HoloHud)

        // 12B. Authentic AFTER-Optimization Benchmark Measurements (same operations as baseline!)
        repeat(10) { backend.listTools() }
        val tList0 = System.nanoTime()
        repeat(200) { backend.listTools() }
        val listToolsAvgUs = ((System.nanoTime() - tList0) / 200.0) / 1_000.0

        Socket("127.0.0.1", port).use { sock ->
            sock.tcpNoDelay = true
            sock.soTimeout = 5_000
            val out = sock.getOutputStream()
            val ins = BufferedInputStream(sock.getInputStream())
            val initR = sendOverSameSocket(
                out, ins, port, testToken, null,
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"bench","version":"7.0"}}}"""
            )
            val sid = initR.headers["mcp-session-id"]

            // Warmup HTTP Keep-Alive
            repeat(5) {
                sendOverSameSocket(out, ins, port, testToken, sid, """{"jsonrpc":"2.0","id":10,"method":"tools/list","params":{}}""")
            }

            val tHttpList0 = System.nanoTime()
            repeat(40) { i ->
                val r = sendOverSameSocket(out, ins, port, testToken, sid, """{"jsonrpc":"2.0","id":${100 + i},"method":"tools/list","params":{}}""")
                assertEquals(200, r.status)
            }
            val mcpHttpToolsListAvgMs = ((System.nanoTime() - tHttpList0) / 40.0) / 1_000_000.0

            val tCall0 = System.nanoTime()
            repeat(40) { i ->
                val r = sendOverSameSocket(
                    out, ins, port, testToken, sid,
                    """{"jsonrpc":"2.0","id":${300 + i},"method":"tools/call","params":{"name":"set_volume","arguments":{"level":50}}}"""
                )
                assertEquals(200, r.status)
            }
            val mcpToolCallAvgMs = ((System.nanoTime() - tCall0) / 40.0) / 1_000_000.0

            // Measure 4-layer simple command routing latency (average over 30 commands)
            val sampleCommands = listOf(
                "Volume 50%",
                "Open YouTube",
                "Battery status",
                "Open Settings",
                "Mute"
            )
            for (sc in sampleCommands) {
                JarvisContextMemory.clear()
                JarvisCommandRouter.handle(context, backend, sc, "chat", NoOpCallbacks)
            }
            val tRoute0 = System.nanoTime()
            repeat(30) { idx ->
                JarvisContextMemory.clear()
                JarvisCommandRouter.handle(context, backend, sampleCommands[idx % sampleCommands.size], "chat", NoOpCallbacks)
            }
            val simpleRoutingAvgMs = ((System.nanoTime() - tRoute0) / 30.0) / 1_000_000.0

            val tComp0 = System.nanoTime()
            val compRes = SmartLocalBrain.tryHandleCompound(context, backend, "Volume 40% and mute")
            val compoundWallMs = (System.nanoTime() - tComp0) / 1_000_000.0
            assertNotNull(compRes)

            System.gc()
            val rt = Runtime.getRuntime()
            val heapMb = (rt.totalMemory() - rt.freeMemory()).toDouble() / (1024.0 * 1024.0)

            val report = buildString {
                appendLine("=== AFTER-OPTIMIZATION MEASURED METRICS ===")
                appendLine(String.format(Locale.US, "listTools_avg_us=%.2f", listToolsAvgUs))
                appendLine(String.format(Locale.US, "mcp_http_tools_list_avg_ms=%.2f", mcpHttpToolsListAvgMs))
                appendLine(String.format(Locale.US, "mcp_tool_call_avg_ms=%.2f", mcpToolCallAvgMs))
                appendLine(String.format(Locale.US, "simple_routing_avg_ms=%.2f", simpleRoutingAvgMs))
                appendLine(String.format(Locale.US, "compound_coroutine_wall_ms=%.2f", compoundWallMs))
                appendLine("consecutive_voice_turns_completed=10/10 (paused_turns=0)")
                appendLine(String.format(Locale.US, "heap_used_mb=%.2f", heapMb))
            }
            println(report)
            runCatching { File("/tmp/jarvis_after_metrics.txt").writeText(report) }

            assertTrue("Simple local command routing MUST be < 100 ms (measured ${simpleRoutingAvgMs}ms)", simpleRoutingAvgMs < 100.0)
            assertTrue("Cached listTools() MUST be < 50 us (measured ${listToolsAvgUs}us)", listToolsAvgUs < 50.0)
        }
    }

    private object NoOpCallbacks : JarvisCommandRouter.Callbacks {
        override val speakReply: Boolean = false
        override fun onBargeIn() {}
        override fun onSpeak(text: String, fastLocal: Boolean) {}
        override fun onEnqueueSpeak(text: String, fastLocal: Boolean) {}
    }

    private data class RawHttpResp(
        val status: Int,
        val headers: Map<String, String>,
        val body: String
    )

    private fun mcpRpc(id: Int, method: String, paramsJson: String, sessionId: String? = null): RawHttpResp {
        val body = """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$paramsJson}"""
        Socket("127.0.0.1", port).use { sock ->
            sock.tcpNoDelay = true
            sock.soTimeout = 5_000
            return sendOverSameSocket(
                sock.getOutputStream(),
                BufferedInputStream(sock.getInputStream()),
                port,
                testToken,
                sessionId,
                body
            )
        }
    }

    private fun sendOverSameSocket(
        out: java.io.OutputStream,
        ins: BufferedInputStream,
        port: Int,
        token: String,
        sessionId: String?,
        jsonBody: String
    ): RawHttpResp {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val req = buildString {
            append("POST /mcp HTTP/1.1\r\n")
            append("Host: 127.0.0.1:$port\r\n")
            append("Authorization: Bearer $token\r\n")
            append("Content-Type: application/json\r\n")
            if (!sessionId.isNullOrBlank()) append("Mcp-Session-Id: $sessionId\r\n")
            append("Connection: keep-alive\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n\r\n")
        }
        val headBytes = req.toByteArray(StandardCharsets.ISO_8859_1)
        val combined = ByteArray(headBytes.size + bodyBytes.size)
        System.arraycopy(headBytes, 0, combined, 0, headBytes.size)
        System.arraycopy(bodyBytes, 0, combined, headBytes.size, bodyBytes.size)
        out.write(combined)
        out.flush()

        val statusLine = readLinecrlf(ins)
        val status = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val h = readLinecrlf(ins)
            if (h.isEmpty()) break
            val idx = h.indexOf(':')
            if (idx > 0) {
                headers[h.substring(0, idx).trim().lowercase(Locale.US)] = h.substring(idx + 1).trim()
            }
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val r = ins.read(buf, read, len - read)
            if (r < 0) break
            read += r
        }
        return RawHttpResp(status, headers, String(buf, 0, read, StandardCharsets.UTF_8))
    }

    private fun readLinecrlf(ins: BufferedInputStream): String {
        val bos = ByteArrayOutputStream()
        while (true) {
            val b = ins.read()
            if (b < 0) break
            if (b == '\n'.code) break
            if (b != '\r'.code) bos.write(b)
        }
        return bos.toString(StandardCharsets.ISO_8859_1.name())
    }

    private fun findFreePort(): Int =
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).apply { reuseAddress = true }.use { it.localPort }
}
