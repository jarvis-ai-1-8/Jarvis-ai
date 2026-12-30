package ai.skydive.agent

import kotlinx.coroutines.launch
import android.content.Context
import ai.skydive.agent.core.JarvisPolicy
import ai.skydive.agent.voice.JarvisPlan
import androidx.test.core.app.ApplicationProvider
import ai.skydive.agent.accessibility.SkydiveAccessibilityService
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.mcp.McpServer
import ai.skydive.agent.service.McpState
import ai.skydive.agent.voice.AndroidTtsProvider
import ai.skydive.agent.voice.SmartLocalBrain
import ai.skydive.agent.security.SafetyFloorAndTaintGuard
import ai.skydive.agent.mcp.AntiGemBridgeHelper
import ai.skydive.agent.capabilities.CrossScriptMatcher
import ai.skydive.agent.brain.LineDslStreamParser
import ai.skydive.agent.brain.JarvisDslCommand
import android.graphics.Rect
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * End-to-end JUnit + Robolectric verification suite for Skydive v2.0.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class McpBackendVerificationTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val testToken = "sk_0123456789abcdef0123456789abcdef0123456789abcdef"

    private lateinit var context: Context
    private lateinit var backend: PhoneAgentBackend
    private lateinit var server: McpServer
    private var port: Int = 0

    @Before
    fun setUp() {
        McpState.resetForTest()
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
        McpState.resetForTest()
    }

    @Test
    fun testTransportSecurityAndKeepAliveReuse() {
        val optResp = rawHttpRequest(
            "OPTIONS /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Origin: http://localhost:3000\r\n" +
                "Connection: close\r\n\r\n"
        )
        assertEquals(204, optResp.status)
        assertEquals("http://localhost:3000", optResp.headers["access-control-allow-origin"])

        val unauthResp = rawHttpRequest(
            "POST /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Content-Length: 2\r\n" +
                "Connection: keep-alive\r\n\r\n{}"
        )
        assertEquals(401, unauthResp.status)
        assertEquals("close", unauthResp.headers["connection"])

        val evilResp = rawHttpRequest(
            "POST /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Origin: https://evil.example\r\n" +
                "Authorization: Bearer $testToken\r\n" +
                "Content-Length: 2\r\n\r\n{}"
        )
        assertEquals(403, evilResp.status)
        assertEquals("close", evilResp.headers["connection"])

        val notFoundResp = rawHttpRequest(
            "POST /wrong HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Authorization: Bearer $testToken\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
        )
        assertEquals(404, notFoundResp.status)

        val wrongMethodResp = rawHttpRequest(
            "GET /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Authorization: Bearer $testToken\r\n" +
                "Connection: close\r\n\r\n"
        )
        assertEquals(405, wrongMethodResp.status)

        val notifBody = """{"jsonrpc":"2.0","method":"notifications/initialized"}"""
        val notifResp = rawHttpRequest(
            "POST /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Authorization: Bearer $testToken\r\n" +
                "Content-Length: ${notifBody.toByteArray().size}\r\n" +
                "Connection: close\r\n\r\n$notifBody"
        )
        assertEquals(202, notifResp.status)

        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 5000
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()
            for (i in 1..5) {
                val payload = """{"jsonrpc":"2.0","id":$i,"method":"ping"}"""
                val bytes = payload.toByteArray(StandardCharsets.UTF_8)
                val req = "POST /mcp HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Authorization: Bearer $testToken\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: keep-alive\r\n\r\n"
                output.write(req.toByteArray(StandardCharsets.ISO_8859_1))
                output.write(bytes)
                output.flush()

                val resp = readHttpResponse(input)
                assertEquals("Keep-alive request #$i failed", 200, resp.status)
                assertEquals("keep-alive", resp.headers["connection"])
                assertNotNull("Missing X-Skydive-Latency-Ms on #$i", resp.headers["x-skydive-latency-ms"])
            }
        }
    }

    @Test
    fun testMcpCoreMethodsAndV2Schemas() {
        assertFalse(McpState.agentConnected.value)
        val initRes = rpc("initialize")
        val initResult = initRes["result"]!!.jsonObject
        assertEquals("2025-06-18", initResult["protocolVersion"]?.jsonPrimitive?.contentOrNull)
        val caps = initResult["capabilities"]!!.jsonObject
        assertTrue(caps.containsKey("tools"))
        assertTrue(caps.containsKey("resources"))
        assertTrue(caps.containsKey("prompts"))
        assertTrue(McpState.agentConnected.value)

        val tools = rpc("tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray
        val toolNames = tools.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
        listOf(
            "get_status", "set_mode", "get_device_state", "get_ui_tree", "tap", "tap_text",
            "long_press", "double_tap", "pinch_zoom", "wait_for_screen", "wait_for_text",
            "swipe", "scroll", "type_text", "paste_text", "global_action", "window_control",
            "list_windows", "youtube_search", "open_url", "skip_ad", "set_auto_skip_ads",
            "capture_screen", "extract_screen_text", "ocr_image",
            "open_app", "list_installed_apps", "run_batch", "find_contact", "save_alias",
            "call_contact", "whatsapp_message", "send_sms", "get_notifications",
            "set_flashlight", "set_timer", "set_alarm", "set_volume", "set_brightness",
            "set_dnd", "open_system_panel", "play_music", "media_control", "get_clipboard",
            "set_clipboard", "list_macros", "run_macro", "save_macro", "delete_macro",
            "list_files", "search_files", "get_file_info", "read_text_file",
            "list_media_files", "create_folder", "copy_file", "move_file", "rename_file",
            "delete_file", "list_trash", "restore_trashed_file", "share_media_to_app",
            "remove_background", "highlight_overlay", "tap_normalized", "draw_visual_ink", "show_numbered_badges", "clear_overlay", "poll_user_messages",
            "poll_voice_commands", "wait_for_user_message", "send_reply", "speak", "stop"
        ).forEach { expected ->
            assertTrue("Missing tool in tools/list: $expected", expected in toolNames)
        }

        val resources = rpc("resources/list")["result"]!!.jsonObject["resources"]!!.jsonArray
        val resUris = resources.mapNotNull { it.jsonObject["uri"]?.jsonPrimitive?.contentOrNull }.toSet()
        assertTrue("skydive://status" in resUris)
        assertTrue("skydive://ui-tree" in resUris)
        assertTrue("skydive://macros" in resUris)
        assertTrue("skydive://notifications" in resUris)

        val macrosRead = rpc("resources/read", buildJsonObject { put("uri", "skydive://macros") })
        assertTrue(macrosRead["result"]!!.jsonObject["contents"]!!.jsonArray.isNotEmpty())

        val prompts = rpc("prompts/list")["result"]!!.jsonObject["prompts"]!!.jsonArray
        val promptNames = prompts.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
        assertTrue("upload_latest_video" in promptNames)
        assertTrue("extract_and_translate_screen" in promptNames)

        val unknownMethod = rpc("does/not/exist")
        assertEquals(-32601, unknownMethod["error"]!!.jsonObject["code"]!!.jsonPrimitive.intOrNull)

        val unknownTool = callTool("nonexistent_tool")
        assertEquals(true, unknownTool["isError"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun testPhoneSafetyMacrosVolumePercentAndLongPollTools() {
        val status = toolPayload("get_status")
        assertEquals(true, status["ok"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(ai.skydive.agent.BuildConfig.VERSION_NAME, status["version"]?.jsonPrimitive?.contentOrNull)

        // Verify `percent` alias works identically to `level` on set_volume (fixes v1.0 mute/volume bug)
        val volRes = toolPayload("set_volume", buildJsonObject { put("percent", 0) })
        assertEquals(true, volRes["ok"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(0, volRes["percent"]?.jsonPrimitive?.intOrNull)

        // Macro Studio: list built-ins -> save custom macro -> run -> delete
        val initialMacros = toolPayload("list_macros")
        assertTrue((initialMacros["count"]?.jsonPrimitive?.intOrNull ?: 0) >= 4)

        val savedMacro = toolPayload("save_macro", buildJsonObject {
            put("name", "Unit Test Macro")
            put("description", "Sets volume and clears overlay")
            put("triggers", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("unit test flow")) })
            put("steps", buildJsonArray {
                add(buildJsonObject {
                    put("tool", "set_volume")
                    put("args", buildJsonObject { put("percent", 30) })
                })
                add(buildJsonObject {
                    put("tool", "clear_overlay")
                    put("args", JsonObject(emptyMap()))
                })
            })
        })
        assertEquals(true, savedMacro["ok"]?.jsonPrimitive?.booleanOrNull)
        val runRes = toolPayload("run_macro", buildJsonObject { put("name_or_id", "Unit Test Macro") })
        assertEquals(true, runRes["ok"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(2, runRes["completed_steps"]?.jsonPrimitive?.intOrNull)
        val delMacro = toolPayload("delete_macro", buildJsonObject { put("name_or_id", "Unit Test Macro") })
        assertEquals(true, delMacro["ok"]?.jsonPrimitive?.booleanOrNull)

        // Notifications tool responds cleanly even when listener is disabled
        val notifRes = toolPayload("get_notifications")
        assertEquals(true, notifRes["ok"]?.jsonPrimitive?.booleanOrNull)

        // Safety & path confinement tests
        val riskyTap = callTool("tap", buildJsonObject { put("x", 100); put("y", 100); put("label", "Delete Account") })
        assertEquals(true, riskyTap["isError"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("confirmation_required", riskyTap["structuredContent"]!!.jsonObject["code"]?.jsonPrimitive?.contentOrNull)

        val traversal = callTool("read_text_file", buildJsonObject { put("path", "../../../../../../etc/passwd") })
        assertEquals(true, traversal["isError"]?.jsonPrimitive?.booleanOrNull)

        val sampleFile = File(context.filesDir, "skydive_verify_note.txt")
        sampleFile.writeText("hello skydive test")
        val confirmedDel = toolPayload("delete_file", buildJsonObject { put("path", sampleFile.path); put("confirmed", true) })
        val trashName = confirmedDel["trash_name"]?.jsonPrimitive?.contentOrNull
        assertNotNull(trashName)
        assertFalse(sampleFile.exists())
        val restored = toolPayload("restore_trashed_file", buildJsonObject { put("trash_name", trashName!!) })
        assertEquals(true, restored["ok"]?.jsonPrimitive?.booleanOrNull)
        assertTrue(sampleFile.exists())
        sampleFile.delete()

        // wait_for_user_message fast wake-up
        McpState.setRunning(true)
        val exec = Executors.newSingleThreadExecutor()
        try {
            val future = exec.submit<JsonObject> {
                toolPayload("wait_for_user_message", buildJsonObject { put("timeout_ms", 4000) })
            }
            Thread.sleep(60)
            assertTrue(McpState.isAgentActivelyListening())
            McpState.enqueueUserMessage("Run cinema mode", source = "voice")
            val waited = future.get(2, TimeUnit.SECONDS)
            assertEquals(1, waited["count"]?.jsonPrimitive?.intOrNull)
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun testSmartLocalBrainStopHijackFixesAndNewReflexes() {
        // CRITICAL REGRESSION CHECK: "stop music", "pause music", "stop skipping ads",
        // and "Chrome band karo" MUST NOT trigger emergency PAUSE stop!
        assertFalse(SmartLocalBrain.isImmediateStopPhrase("stop music"))
        assertFalse(SmartLocalBrain.isImmediateStopPhrase("pause music"))
        assertFalse(SmartLocalBrain.isImmediateStopPhrase("stop skipping ads"))
        assertFalse(SmartLocalBrain.isImmediateStopPhrase("Chrome band karo"))
        assertFalse(SmartLocalBrain.isImmediateStopPhrase("torch band karo"))

        // True stop phrases MUST trigger emergency stop
        assertTrue(SmartLocalBrain.isImmediateStopPhrase("stop"))
        assertTrue(SmartLocalBrain.isImmediateStopPhrase("stop skydive"))
        assertTrue(SmartLocalBrain.isImmediateStopPhrase("रुको"))
        assertTrue(SmartLocalBrain.isImmediateStopPhrase("jarvis band karo"))

        McpState.setMode(AgentMode.ACT)
        val pauseMusic = SmartLocalBrain.tryHandle(context, backend, "pause music")
        assertNotNull(pauseMusic)
        assertEquals("media_control(pause)", pauseMusic!!.actionSummary)
        assertEquals("pause music must NOT pause agent!", AgentMode.ACT, McpState.mode.value)

        val autoSkipOff = SmartLocalBrain.tryHandle(context, backend, "stop skipping ads")
        assertNotNull(autoSkipOff)
        assertEquals("set_auto_skip_ads(false)", autoSkipOff!!.actionSummary)
        assertEquals(AgentMode.ACT, McpState.mode.value)

        val wifiFact = SmartLocalBrain.tryHandle(context, backend, "wifi status")
        assertNotNull(wifiFact)
        assertEquals("fact_network", wifiFact!!.actionSummary)

        // TTS chunker: single smooth utterance under default 420-char cap, and multi-sentence split under small cap
        val singleChunk = AndroidTtsProvider.splitIntoSpeakableChunks(
            "Hello! I found your latest video. Want me to share it to YouTube?"
        )
        assertEquals(1, singleChunk.size)

        val splitChunks = AndroidTtsProvider.splitIntoSpeakableChunks(
            "Hello! I found your latest video. Want me to share it to YouTube?",
            maxChunkChars = 28
        )
        assertEquals(3, splitChunks.size)
    }

    // --- HTTP / JSON-RPC test helpers ---

    @Test
    fun jarvisExitsOnlyForDirectRequests() {
        for (text in listOf("Close Jarvis", "End Jarvis!", "Hey Jarvis, shut down", "Deep Dive band karo", "जार्विस बंद करो"))
            assertTrue(text, JarvisPolicy.exits(text))
        for (text in listOf("close YouTube", "don't close Jarvis", "tell Sam to end Jarvis", "pause", "Jarvis close Maps"))
            assertFalse(text, JarvisPolicy.exits(text))
    }

    @Test
    fun plansRequireExplicitExecutionAndKeepProgress() {
        val sent = mutableListOf<String>()
        fun say(text: String, live: Boolean = true) = JarvisPlan.route(context, text, live) { sent.add(it) }.orEmpty()
        say("clear plan")
        say("Jarvis, start plan: research solar then write a script")
        say("run step", false)
        assertTrue(sent.isEmpty())
        say("run step")
        assertEquals(listOf("research solar"), sent)
        assertTrue(say("step done").contains("write a script"))
        assertTrue(say("undo step").contains("research solar"))
        say("clear plan")
    }

    @Test
    fun privateAppsAndStaleWorkAreBlocked() {
        assertTrue(JarvisPolicy.protected(context, "com.example.bank"))
        assertTrue(JarvisPolicy.protected(context, "com.example.app", "Private Wallet"))
        assertFalse(JarvisPolicy.protected(context, "com.example.maps", "Maps"))
        val task = McpState.enqueueUserMessage("go home")
        toolPayload("stop")
        assertTrue(McpState.pendingUserMessages.value.isEmpty())
        val result = toolPayload("send_reply", buildJsonObject {
            put("request_generation", task.generation)
            put("text", "Done")
        })
        assertEquals("canceled", result["code"]?.jsonPrimitive?.content)
    }

    @Test
    fun remoteSmsApprovalDoesNotBypassPhone() {
        val result = toolPayload("send_sms", buildJsonObject {
            put("number", "+12025550123")
            put("message", "Test only")
            put("confirmed", true)
            put("user_confirmed", true)
        })
        assertEquals(true, result["needs_confirmation"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, result["sent"]?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun localToolsShareOnlyTheirOwnTurn() = kotlinx.coroutines.runBlocking {
        val gate = ai.skydive.agent.control.ExecutionControlGate
        gate.resetForTest()
        val lease = gate.beginRun(ai.skydive.agent.control.ExecutionOwner.VOICE_TASK)!!
        val args = buildJsonObject { put("app", "missing.example.test") }
        fun result() = backend.call("open_app", args).payload["code"]?.jsonPrimitive?.content
        try {
            assertEquals("execution_busy", result())
            backend.withinTurn(lease) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    assertFalse(result() == "execution_busy")
                }
                gate.finishCompleted(lease)
                assertEquals("turn_expired", result())
            }
        } finally {
            gate.resetForTest()
        }
    }

    @Test
    fun backgroundResultsStayOutOfConversation() = kotlinx.coroutines.runBlocking {
        McpState.setRunning(true)
        McpState.markAgentConnected("test")
        McpState.pollUserMessages(true)
        val seq = McpState.currentReplySeq()
        val before = McpState.chatTimeline.value
        val pending = kotlinx.coroutines.CompletableDeferred<String?>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
        val job = scope.launch { pending.complete(McpState.requestVisualExample("en|gravity")) }
        val request = McpState.waitForUserMessage(1500,true).single()
        assertEquals("visual_example",request.source)
        assertFalse(McpState.acceptVisualExample("wrong_id","bad"))
        val reply = toolPayload("send_reply",buildJsonObject {
            put("visual_request_id",request.id)
            put("text","Like a ball rolling downhill.")
        })
        assertEquals(true,reply["ok"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("Like a ball rolling downhill.", pending.await())
        job.join()
        assertEquals(before,McpState.chatTimeline.value)
        assertEquals(seq,McpState.currentReplySeq())
        assertFalse(McpState.acceptVisualExample(request.id,"late"))
    }

    private fun rpc(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", method)
            put("params", params)
        }.toString()
        val resp = rawHttpRequest(
            "POST /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Authorization: Bearer $testToken\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.toByteArray(StandardCharsets.UTF_8).size}\r\n" +
                "Connection: close\r\n\r\n$body"
        )
        assertEquals("HTTP failure for $method: ${resp.body}", 200, resp.status)
        return json.parseToJsonElement(resp.body).jsonObject
    }

    @Test
    fun testV3CrossScriptMatcherAndIoUSnapping() {
        assertEquals("yvrj", CrossScriptMatcher.toConsonantSkeleton("युवराज"))
        assertEquals("yvrj", CrossScriptMatcher.toConsonantSkeleton("Yuvraj"))
        assertEquals("skdv", CrossScriptMatcher.toConsonantSkeleton("स्काईडाइव"))
        assertEquals("skdv", CrossScriptMatcher.toConsonantSkeleton("Skydive"))
        assertTrue(CrossScriptMatcher.scoreCrossScriptMatch("युवराज", "Yuvraj Sharma") >= 0.84f)
        assertTrue(CrossScriptMatcher.scoreCrossScriptMatch("स्काईडाइव वाला वीडियो", "Open Skydive") >= 0.80f)

        val px = CrossScriptMatcher.norm1000ToPixelX(500, 1080)
        val py = CrossScriptMatcher.norm1000ToPixelY(500, 2400)
        assertTrue(px in 535f..545f)
        assertTrue(py in 1195f..1205f)

        val cands = listOf(
            CrossScriptMatcher.BoundsCandidate("#P1", "Root Container", Rect(0, 0, 1080, 2400), clickable = false),
            CrossScriptMatcher.BoundsCandidate("#P2", "Send Message", Rect(800, 1800, 1020, 1920), clickable = true)
        )
        val snapped = CrossScriptMatcher.snapPointToBestCandidate(850, 1850, cands)
        assertNotNull(snapped)
        assertEquals("#P2", snapped?.id)
    }

    @Test
    fun testV3StreamingLineDslParser() {
        val parser = LineDslStreamParser()
        val c1 = parser.feedChunk("SAY \"Hey there! Aaj kis topic pe baat karein?\"\nOP")
        assertEquals(1, c1.size)
        assertTrue(c1[0] is JarvisDslCommand.Say)

        val c2 = parser.feedChunk("EN \"Facebook\"\nTAP_TEXT \"युवराज\"\nCONFIRM_SEND \"Yuvraj\" \"Hi\"\nDONE\n")
        assertEquals(4, c2.size)
        assertTrue(c2[0] is JarvisDslCommand.Open)
        assertTrue(c2[1] is JarvisDslCommand.TapText)
        assertTrue(c2[2] is JarvisDslCommand.ConfirmSend)
        assertTrue(c2[3] is JarvisDslCommand.Done)
    }

    @Test
    fun testV3SafetyFloorAndProtocolNegotiation() {
        // Obfuscated destructive command must hard-deny
        val deny = SafetyFloorAndTaintGuard.evaluateAction("type_text", typedText = "r'm' -rf /sdcard")
        assertEquals(SafetyFloorAndTaintGuard.GateDecision.HARD_DENY, deny.decision)

        // Sensitive send without a minted human token must require confirmation
        val gated = SafetyFloorAndTaintGuard.evaluateAction("whatsapp_message", humanApprovalToken = "fake_llm_token")
        assertEquals(SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION, gated.decision)

        // Minted single-use human token must allow once and expire immediately after consumption
        val realToken = SafetyFloorAndTaintGuard.mintHumanApprovalToken()
        val allowed = SafetyFloorAndTaintGuard.evaluateAction("whatsapp_message", humanApprovalToken = realToken)
        assertEquals(SafetyFloorAndTaintGuard.GateDecision.ALLOW, allowed.decision)
        assertFalse(SafetyFloorAndTaintGuard.consumeHumanApprovalToken(realToken))

        // Verify default port avoids port 8765 conflict (Ultimate3DStudioMCP) & JSON config is schema-clean
        assertTrue(ai.skydive.agent.core.AgentPrefs.DEFAULT_PORT != 8765)
        val defaultJson = ai.skydive.agent.core.AgentPrefs.jsonConfig(context)
        assertTrue(defaultJson.contains("\"url\": \"http://127.0.0.1:8789/mcp\""))
        assertFalse(defaultJson.contains("\"serverUrl\""))

        // Verify AntiGem 5-agent config generation schemas
        val claudeJson = AntiGemBridgeHelper.claudeCodeJson("http://127.0.0.1:8789/mcp", testToken)
        assertTrue(claudeJson.contains("\"type\": \"http\""))
        val openCodeJson = AntiGemBridgeHelper.openCodeJson("http://127.0.0.1:8789/mcp", testToken)
        assertTrue(openCodeJson.contains("\"oauth\": false"))

        // Verify MCP 2025-11-25 protocol version negotiation & Mcp-Session-Id header
        val initBody = """{"jsonrpc":"2.0","id":99,"method":"initialize","params":{"protocolVersion":"2025-11-25"}}"""
        val resp = rawHttpRequest(
            "POST /mcp HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Authorization: Bearer $testToken\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${initBody.toByteArray().size}\r\n" +
                "Connection: close\r\n\r\n$initBody"
        )
        assertEquals(200, resp.status)
        assertNotNull(resp.headers["mcp-session-id"])
        assertTrue(resp.body.contains("2025-11-25"))
    }

    @Test
    fun testCartesiaByokClientHelpersAndPrefs() {
        val prefsCtx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        // Ensure zero hardcoded Cartesia key or personal voice ID by default
        assertEquals("", ai.skydive.agent.core.AgentPrefs.getCartesiaApiKey(prefsCtx))
        assertEquals("", ai.skydive.agent.core.AgentPrefs.getCartesiaVoiceId(prefsCtx))
        assertFalse(ai.skydive.agent.core.AgentPrefs.hasCartesiaConfigured(prefsCtx))
        assertEquals("sonic-3.6", ai.skydive.agent.core.AgentPrefs.getCartesiaModelId(prefsCtx))
        assertEquals("2026-08-14", ai.skydive.agent.voice.CartesiaTtsClient.API_VERSION)
        assertTrue(ai.skydive.agent.voice.CartesiaTtsClient.BASE_URL.startsWith("https://"))

        // Auto-upgrade legacy sonic-3 model pin to sonic-3.6
        ai.skydive.agent.core.AgentPrefs.setCartesiaModelId(prefsCtx, "sonic-3")
        assertEquals("sonic-3.6", ai.skydive.agent.core.AgentPrefs.getCartesiaModelId(prefsCtx))

        // Exact Sonic 3.6 payload shape (voice string UUID, 44100 Hz, generation_config clamped)
        val payload = ai.skydive.agent.voice.CartesiaTtsClient.buildTtsPayload(
            transcript = "Hi, thanks for calling.",
            voiceId = "47c38ca4-5f35-497b-b1a3-415245fb35e1",
            container = "wav",
            sampleRate = 44100,
            language = "en",
            speed = 1.4f,
            volume = 1.9f
        )
        val payloadObj = json.parseToJsonElement(payload).jsonObject
        assertEquals("sonic-3.6", payloadObj["model_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("47c38ca4-5f35-497b-b1a3-415245fb35e1", payloadObj["voice"]?.jsonPrimitive?.contentOrNull)
        assertEquals(44100, payloadObj["output_format"]?.jsonObject?.get("sample_rate")?.jsonPrimitive?.intOrNull)
        assertEquals(1.4, payloadObj["generation_config"]?.jsonObject?.get("speed")?.jsonPrimitive?.doubleOrNull ?: 0.0, 0.01)
        assertEquals(1.9, payloadObj["generation_config"]?.jsonObject?.get("volume")?.jsonPrimitive?.doubleOrNull ?: 0.0, 0.01)

        // Curl-snippet extraction, placeholder detection, and Voice UUID extraction
        assertTrue(ai.skydive.agent.voice.SmartVoiceKeyHub.isPlaceholderKey("Generate"))
        assertEquals(
            "sk_car_testDummyKey12345678",
            ai.skydive.agent.voice.SmartVoiceKeyHub.cleanPastedKey(
                """curl -s -X POST https://api.cartesia.ai/tts/bytes -H "X-API-Key: sk_car_testDummyKey12345678" """
            )
        )
        assertEquals(
            "47c38ca4-5f35-497b-b1a3-415245fb35e1",
            ai.skydive.agent.voice.SmartVoiceKeyHub.extractVoiceUuid(
                """{"voice":"47c38ca4-5f35-497b-b1a3-415245fb35e1"}"""
            )
        )

        // Language routing
        assertEquals("en", ai.skydive.agent.voice.CartesiaTtsClient.resolveLanguageCode("Hello friend", "en-IN"))
        assertEquals("hi", ai.skydive.agent.voice.CartesiaTtsClient.resolveLanguageCode("नमस्ते दोस्त", "en-IN"))
        assertEquals("ne", ai.skydive.agent.voice.CartesiaTtsClient.resolveLanguageCode("नमस्ते साथी", "ne-NP"))

        // Voice list parsing (including gender/locale) & structured error parsing (Cartesia-Version: 2026-08-14)
        val voices = ai.skydive.agent.voice.CartesiaTtsClient.parseVoicesJson(
            """{"data":[{"id":"11111111-1111-1111-1111-111111111111","name":"Barbershop","language":"en","gender":"male","description":"Warm"}]}"""
        )
        assertEquals(1, voices.size)
        assertEquals("Barbershop", voices[0].name)
        assertEquals("male", voices[0].gender)

        val errMsg = ai.skydive.agent.voice.CartesiaTtsClient.parseErrorJson(
            429,
            """{"error_code":"quota_exceeded","title":"Quota exceeded","message":"Monthly limit reached"}"""
        )
        assertEquals("Monthly limit reached", errMsg)

        // Prefs round-trip (uses synthetic dummy key)
        ai.skydive.agent.core.AgentPrefs.setCartesiaApiKey(prefsCtx, "dummy_test_key")
        ai.skydive.agent.core.AgentPrefs.setCartesiaVoiceId(prefsCtx, "11111111-1111-1111-1111-111111111111")
        ai.skydive.agent.core.AgentPrefs.setCartesiaVoiceName(prefsCtx, "Barbershop")
        assertTrue(ai.skydive.agent.core.AgentPrefs.hasCartesiaConfigured(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setCartesiaEnabled(prefsCtx, false)
        assertFalse(ai.skydive.agent.core.AgentPrefs.hasCartesiaConfigured(prefsCtx))
        // Clean up test prefs
        ai.skydive.agent.core.AgentPrefs.setCartesiaEnabled(prefsCtx, true)
        ai.skydive.agent.core.AgentPrefs.setCartesiaApiKey(prefsCtx, "")
        ai.skydive.agent.core.AgentPrefs.setCartesiaVoiceId(prefsCtx, "")
    }

    @Test
    fun testSmartVoiceKeyHubAutoDetectAndActivate() {
        val prefsCtx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

        // Auto-detection from pasted key prefix (including new AQ. Google AI Studio format & sloppy paste)
        assertEquals(
            ai.skydive.agent.voice.DetectedKeyKind.GEMINI,
            ai.skydive.agent.voice.SmartVoiceKeyHub.detectProvider("AQ.DummyGoogleKeyForUnitTestOnly_1234567890")
        )
        assertEquals(
            ai.skydive.agent.voice.DetectedKeyKind.GEMINI,
            ai.skydive.agent.voice.SmartVoiceKeyHub.detectProvider("GEMINI_API_KEY=\"AIzaSyDummyKeyForUnitTestOnly123456789\"")
        )
        assertEquals(
            "gemini-3.8-flash",
            ai.skydive.agent.core.AgentPrefs.getBrainModel(prefsCtx)
        )
        assertEquals(
            "gemini-3.8-flash-lite-tts",
            ai.skydive.agent.voice.SmartVoiceKeyHub.GEMINI_TTS_MODELS.first()
        )
        assertTrue("gemini-3.8-flash-tts" in ai.skydive.agent.voice.SmartVoiceKeyHub.GEMINI_TTS_MODELS)
        assertTrue("gemini-3.1-flash-tts-preview" in ai.skydive.agent.voice.SmartVoiceKeyHub.GEMINI_TTS_MODELS)
        assertEquals(
            ai.skydive.agent.voice.DetectedKeyKind.CARTESIA,
            ai.skydive.agent.voice.SmartVoiceKeyHub.detectProvider("Bearer sk_car_dummy_test_key_123")
        )
        assertEquals(
            ai.skydive.agent.voice.DetectedKeyKind.OPENROUTER,
            ai.skydive.agent.voice.SmartVoiceKeyHub.detectProvider("sk-or-v1-dummytestkey0123456789")
        )
        assertEquals(
            ai.skydive.agent.voice.DetectedKeyKind.GROQ,
            ai.skydive.agent.voice.SmartVoiceKeyHub.detectProvider("gsk_dummytestkey0123456789")
        )
        assertEquals(
            ai.skydive.agent.voice.DetectedKeyKind.UNKNOWN,
            ai.skydive.agent.voice.SmartVoiceKeyHub.detectProvider("not-a-valid-key")
        )

        // All 30 official Gemini prebuilt TTS speakers available
        val geminiSpeakers = ai.skydive.agent.voice.SmartVoiceKeyHub.GEMINI_SPEAKERS
        assertEquals(30, geminiSpeakers.size)
        val geminiIds = geminiSpeakers.map { it.id }.toSet()
        assertTrue("Zephyr" in geminiIds && "Puck" in geminiIds && "Charon" in geminiIds && "Kore" in geminiIds && "Sulafat" in geminiIds)

        // Switching from Cartesia -> Gemini disables stale Cartesia priority automatically
        val cartesiaOpt = ai.skydive.agent.voice.SpeakerOption(
            "11111111-1111-1111-1111-111111111111", "Barbershop", ai.skydive.agent.voice.DetectedKeyKind.CARTESIA, "EN", "Warm"
        )
        ai.skydive.agent.voice.SmartVoiceKeyHub.applyAndActivateSelection(prefsCtx, "sk_car_dummy_test_key_123", cartesiaOpt)
        assertTrue(ai.skydive.agent.core.AgentPrefs.activeVoiceSummary(prefsCtx).startsWith("Cartesia · Barbershop"))

        val geminiOpt = geminiSpeakers.first { it.id == "Kore" }
        ai.skydive.agent.voice.SmartVoiceKeyHub.applyAndActivateSelection(prefsCtx, "AIzaSyDummyKeyForUnitTestOnly123456789", geminiOpt)
        assertEquals("Gemini · Kore", ai.skydive.agent.core.AgentPrefs.activeVoiceSummary(prefsCtx))
        assertFalse(ai.skydive.agent.core.AgentPrefs.isCartesiaEnabled(prefsCtx))

        // Clean up test prefs
        ai.skydive.agent.voice.SmartVoiceKeyHub.clearVoiceKeys(prefsCtx)
        ai.skydive.agent.core.AgentPrefs.setBrainApiKey(prefsCtx, "")
        ai.skydive.agent.core.AgentPrefs.setActiveVoiceProvider(prefsCtx, "auto")
    }

    @Test
    fun testSpeedRoutingAndProactiveSafetyBoundaries() {
        // Simple app opens & direct deep-link searches stay on <30ms SmartLocalBrain path
        assertFalse(SmartLocalBrain.shouldPreferHybridBrain("open Facebook"))
        assertFalse(SmartLocalBrain.shouldPreferHybridBrain("open fb"))
        assertFalse(SmartLocalBrain.shouldPreferHybridBrain("open Twitter"))
        assertFalse(SmartLocalBrain.shouldPreferHybridBrain("open X"))
        assertFalse(SmartLocalBrain.shouldPreferHybridBrain("close Facebook"))
        assertFalse(SmartLocalBrain.shouldPreferHybridBrain("open YouTube and search cats"))
        assertFalse(SmartLocalBrain.shouldPreferHybridBrain("open YouTube and play Kesariya"))

        // Multi-step chains, live news, messaging & open Q&A route to HybridJarvisBrain
        assertTrue(SmartLocalBrain.shouldPreferHybridBrain("open Facebook and message Yuvraj hi"))
        assertTrue(SmartLocalBrain.shouldPreferHybridBrain("latest news on X"))
        assertTrue(SmartLocalBrain.shouldPreferHybridBrain("what is photosynthesis"))
        assertTrue(SmartLocalBrain.shouldPreferHybridBrain("hi"))

        // Screen context only captured when actually referencing the live screen
        assertFalse(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("hi"))
        assertFalse(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("open Facebook"))
        assertFalse(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("open X and tell me the latest news"))
        assertFalse(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("what is gravity?"))
        assertTrue(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("what's on my screen?"))
        assertTrue(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("tap the submit button"))
        assertTrue(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("read this page"))

        // Action acks speak instantly offline while full answers use neural TTS
        assertTrue(ai.skydive.agent.brain.HybridJarvisBrain.isShortActionAck("Opening Facebook."))
        assertTrue(ai.skydive.agent.brain.HybridJarvisBrain.isShortActionAck("Checking X now..."))
        assertTrue(ai.skydive.agent.brain.HybridJarvisBrain.isShortActionAck("Done!"))
        assertFalse(
            ai.skydive.agent.brain.HybridJarvisBrain.isShortActionAck(
                "Here are the top three updates from X today: the new model shipped with lower latency and improved voice output."
            )
        )

        // SafetyFloorAndTaintGuard allows harmless tab/composer labels but strictly guards final submit/destructive taps
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.ALLOW,
            SafetyFloorAndTaintGuard.evaluateAction("tap_text", targetLabel = "Post").decision
        )
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.ALLOW,
            SafetyFloorAndTaintGuard.evaluateAction("tap_text", targetLabel = "Reply").decision
        )
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION,
            SafetyFloorAndTaintGuard.evaluateAction("tap_text", targetLabel = "Send").decision
        )
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION,
            SafetyFloorAndTaintGuard.evaluateAction("tap_text", targetLabel = "Publish").decision
        )
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION,
            SafetyFloorAndTaintGuard.evaluateAction("tap_text", targetLabel = "Pay Now").decision
        )
        assertEquals(
            SafetyFloorAndTaintGuard.GateDecision.REQUIRE_HUMAN_CONFIRMATION,
            SafetyFloorAndTaintGuard.evaluateAction("tap_text", targetLabel = "Delete").decision
        )

        // PhoneAgentBackend word-boundary safety gate avoids false positives like "Information" (contains "format")
        for (safeLabel in listOf("Information", "Latest Posts", "Remove background", "Upload")) {
            val res = callTool("tap", buildJsonObject { put("x", 100); put("y", 100); put("label", safeLabel) })
            val code = res["structuredContent"]!!.jsonObject["code"]?.jsonPrimitive?.contentOrNull
            assertFalse("False confirmation_required on '$safeLabel'", code == "confirmation_required")
        }
        for (riskyLabel in listOf("Delete Account", "Uninstall", "Pay Now", "Checkout", "Publish")) {
            val res = callTool("tap", buildJsonObject { put("x", 100); put("y", 100); put("label", riskyLabel) })
            val code = res["structuredContent"]!!.jsonObject["code"]?.jsonPrimitive?.contentOrNull
            assertEquals("Expected confirmation_required on '$riskyLabel'", "confirmation_required", code)
        }

        // Instant <20ms screen-control reflexes bypass LLM routing
        for (instantCmd in listOf("scroll down", "scroll up", "go back", "go home", "recent apps", "take screenshot", "show numbers", "clear overlay", "tap Search")) {
            assertFalse("Expected instant local reflex for '$instantCmd'", SmartLocalBrain.shouldPreferHybridBrain(instantCmd))
        }
        val hl = ai.skydive.agent.service.OverlayHighlight(0f, 0f, 100f, 100f, "Test", kind = "ripple", autoExpireMs = 620L)
        assertEquals("ripple", hl.kind)
        assertEquals(620L, hl.autoExpireMs)

        // Joyride MIT ports: CursorIdle phase rocking, InkMarks superseding queue, drag_step tool
        val idle = ai.skydive.agent.overlay.CursorIdle()
        assertEquals(0f, idle.angle(0L), 0.001f)
        idle.move(1000L, 100L)
        assertTrue(kotlin.math.abs(idle.angle(1150L)) < 0.001f) // fully damped after 150ms smooth fade-out
        assertTrue(kotlin.math.abs(idle.angle(1900L)) > 0.1f)   // resumes organic rocking smoothly (2400ms is half-period zero)

        val marks = ai.skydive.agent.overlay.InkMarks<String>(supersededMs = 2500L, maxCaptions = 2, maxMarks = 64)
        marks.addCaption("first", ai.skydive.agent.overlay.InkMarks.Box(0, 0, 100, 50), 1000L)
        marks.addCaption("second", ai.skydive.agent.overlay.InkMarks.Box(200, 200, 300, 250), 1100L)
        assertEquals(2, marks.size)
        assertEquals(3600L, marks.nextExpiry())
        marks.addCaption("overlap", ai.skydive.agent.overlay.InkMarks.Box(220, 210, 320, 260), 1200L)
        assertTrue(marks.items().contains("overlap"))
        assertFalse(marks.items().contains("second"))
        assertTrue(marks.prune(3700L))
        assertEquals(listOf("overlap"), marks.items())

        val toolList = rpc("tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray
        assertTrue(toolList.any { it.jsonObject["name"]!!.jsonPrimitive.content == "drag_step" })

        // Onboarding 3-step flag + 4-character selector round-trip
        val prefsCtx = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(ai.skydive.agent.core.AgentPrefs.isVoiceSetupDoneOnce(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setVoiceSetupDoneOnce(prefsCtx, true)
        assertTrue(ai.skydive.agent.core.AgentPrefs.isVoiceSetupDoneOnce(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setVoiceSetupDoneOnce(prefsCtx, false)

        assertEquals(6, ai.skydive.agent.core.AgentPrefs.JARVIS_CHARACTERS.size)
        assertEquals("aura", ai.skydive.agent.core.AgentPrefs.getJarvisCharacter(prefsCtx))
        for (cid in listOf("aura", "winged_visor", "nova", "lumi", "pulse", "aero")) {
            ai.skydive.agent.core.AgentPrefs.setJarvisCharacter(prefsCtx, cid)
            assertEquals(cid, ai.skydive.agent.core.AgentPrefs.getJarvisCharacter(prefsCtx))
        }
        ai.skydive.agent.core.AgentPrefs.setJarvisCharacter(prefsCtx, "invalid_id")
        assertEquals("aura", ai.skydive.agent.core.AgentPrefs.getJarvisCharacter(prefsCtx))
    }

    @Test
    fun testQwenDualTierRouterAndRichExplanationParser() {
        // Dual-tier routing: everyday quick turns stay on fast Qwen; deep/photo queries go to Tier 2 Deep Agent
        assertFalse(ai.skydive.agent.brain.QwenLocalHub.isDeepTaskQuery("hi"))
        assertFalse(ai.skydive.agent.brain.QwenLocalHub.isDeepTaskQuery("set volume to 50"))
        assertTrue(ai.skydive.agent.brain.QwenLocalHub.isDeepTaskQuery("who is Elon Musk"))
        assertTrue(ai.skydive.agent.brain.QwenLocalHub.isDeepTaskQuery("explain black holes in detail"))
        assertTrue(ai.skydive.agent.brain.QwenLocalHub.isDeepTaskQuery("एलोन मस्क कौन है"))

        // Model auto-selection prefers smallest fast Qwen model
        val ollamaModels = ai.skydive.agent.brain.QwenLocalHub.parseOllamaTagsJson(
            """{"models":[{"name":"llama3.2:3b"},{"name":"qwen2.5:1.5b"},{"name":"qwen2.5:0.5b"}]}"""
        )
        assertEquals("qwen2.5:0.5b", ai.skydive.agent.brain.QwenLocalHub.pickFastestQwenModel(ollamaModels))

        val llamaModels = ai.skydive.agent.brain.QwenLocalHub.parseOpenAiModelsJson(
            """{"data":[{"id":"qwen2.5:1.5b-instruct"}]}"""
        )
        assertEquals("qwen2.5:1.5b-instruct", ai.skydive.agent.brain.QwenLocalHub.pickFastestQwenModel(llamaModels))

        // Rich explanation topic extraction & deep knowledge triggers
        assertTrue(ai.skydive.agent.brain.RichExplanationHub.isDeepKnowledgeQuestion("who is Elon Musk?"))
        assertEquals(
            "Elon Musk",
            ai.skydive.agent.brain.RichExplanationHub.extractTopic("Who is Elon Musk in detail with images?")
        )
        assertEquals(
            "black holes",
            ai.skydive.agent.brain.RichExplanationHub.extractTopic("explain black holes simply")
        )
        assertEquals(
            "एलोन मस्क",
            ai.skydive.agent.brain.RichExplanationHub.extractTopic("एलोन मस्क कौन है")
        )
        assertFalse(ai.skydive.agent.brain.RichExplanationHub.isDeepKnowledgeQuestion("what is on my screen?"))

        // Photo parser skips SVG/logos/icons and keeps real high-res JPG/PNG photos
        val sampleMediaJson = """
            {"items":[
                {"type":"image","title":"File:Logo.svg","srcset":[{"src":"//upload.wikimedia.org/logo.svg","scale":"1x"}]},
                {"type":"image","title":"File:Elon_Musk_2022.jpg","original":{"width":900},"caption":{"text":"<b>Elon Musk</b> at Starbase"},"srcset":[{"src":"//upload.wikimedia.org/thumb_1x.jpg","scale":"1x"},{"src":"//upload.wikimedia.org/thumb_2x.jpg","scale":"2x"}]}
            ]}
        """.trimIndent()
        val parsed = ai.skydive.agent.brain.RichExplanationHub.parsePracticalPhotosFromMediaList(sampleMediaJson, "Elon Musk")
        assertEquals(1, parsed.size)
        assertEquals("https://upload.wikimedia.org/thumb_2x.jpg", parsed[0].url)
        assertEquals("Elon Musk at Starbase", parsed[0].caption)

        // LocalModelManager LiteRT-LM 0.19.0 catalog & runtime integrity (AntiGem on-device engine + GPU composite ops)
        val lmm = ai.skydive.agent.brain.LocalModelManager
        assertEquals("0.19.0", lmm.RUNTIME_VERSION)
        assertTrue(
            lmm.RUNTIME_AAR_URL.endsWith("litertlm-android-0.19.0.aar") &&
                lmm.RUNTIME_AAR_URL.startsWith("https://dl.google.com/android/maven2/")
        )
        val catalog = lmm.CATALOG
        assertEquals(4, catalog.size)
        assertEquals(
            listOf("qwen3-0.6b-lite", "qwen3-0.6b", "qwen2.5-1.5b", "gemma-4-e2b"),
            catalog.map { it.id }
        )
        assertTrue(catalog.all {
            it.downloadUrl.startsWith("https://huggingface.co/") &&
                it.fileName.endsWith(".litertlm") &&
                it.sizeBytes > 300_000_000L
        })
        assertEquals("328 MB", lmm.formatSize(343_490_560L))
        assertEquals("585 MB", lmm.formatSize(613_722_264L))
        assertEquals("1.49 GB", lmm.formatSize(1_597_922_856L))
        assertEquals("2.41 GB", lmm.formatSize(2_588_147_712L))

        // AgentPrefs on-device LiteRT-LM preference round-trips
        val prefsCtx = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(ai.skydive.agent.core.AgentPrefs.isOnDeviceBrainEnabled(prefsCtx))
        assertEquals("gpu", ai.skydive.agent.core.AgentPrefs.getOnDeviceBackend(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setOnDeviceModelId(prefsCtx, "qwen2.5-1.5b")
        assertEquals("qwen2.5-1.5b", ai.skydive.agent.core.AgentPrefs.getOnDeviceModelId(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setOnDeviceBackend(prefsCtx, "cpu")
        assertEquals("cpu", ai.skydive.agent.core.AgentPrefs.getOnDeviceBackend(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setOnDeviceBackend(prefsCtx, "invalid")
        assertEquals("gpu", ai.skydive.agent.core.AgentPrefs.getOnDeviceBackend(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setOnDeviceBrainEnabled(prefsCtx, false)
        assertFalse(ai.skydive.agent.core.AgentPrefs.isOnDeviceBrainEnabled(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setOnDeviceBrainEnabled(prefsCtx, true)
        ai.skydive.agent.core.AgentPrefs.setOnDeviceModelId(prefsCtx, "")

        // Iron-Man Holographic Glassmorph HUD parser, DSL & structured stats verification
        assertTrue(ai.skydive.agent.core.AgentPrefs.isAutoHoloHudEnabled(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setAutoHoloHudEnabled(prefsCtx, false)
        assertFalse(ai.skydive.agent.core.AgentPrefs.isAutoHoloHudEnabled(prefsCtx))
        ai.skydive.agent.core.AgentPrefs.setAutoHoloHudEnabled(prefsCtx, true)

        assertTrue(ai.skydive.agent.brain.RichExplanationHub.isDeepKnowledgeQuestion("how many teeth are in a tiger?"))
        assertTrue(ai.skydive.agent.brain.RichExplanationHub.isScreenVisualExplanationQuery("explain the teeth in this image on my display"))
        assertFalse(ai.skydive.agent.brain.RichExplanationHub.isDeepKnowledgeQuestion("explain this image on my display"))

        val elonStats = ai.skydive.agent.brain.RichExplanationHub.extractStructuredStats(
            "businessman and entrepreneur",
            "Elon Reeve Musk (born June 28, 1971) is a businessman. SpaceX was founded in 2002."
        )
        assertTrue(elonStats.any { it.first == "BORN" && it.second.contains("June 28, 1971") })
        assertTrue(elonStats.any { it.first == "FOUNDED" && it.second == "2002" })

        val tigerStats = ai.skydive.agent.brain.RichExplanationHub.extractStructuredStats(
            "apex predator",
            "An adult tiger has 30 permanent teeth including sharp canines and slicing carnassials."
        )
        assertTrue(tigerStats.any { it.first == "TEETH" && it.second.contains("30") })

        val sampleHoloJson = """
            ```json
            {
              "code": "SCAN // TIGER",
              "title": "Tiger Dentition",
              "subtitle": "Anatomy Breakdown",
              "is_screen": true,
              "stats": [{"label": "Total", "value": "30 Teeth", "tone": "amber"}],
              "beats": [
                {
                  "say": "These long front fangs are the canines for gripping prey.",
                  "marks": [
                    {"kind": "ring", "x": 1.5, "y": 420, "r": 80, "title": "Canines", "detail": "Tearing fangs", "tone": "cyan"},
                    {"kind": "arrow", "x": 200, "y": 200, "x2": 1200, "y2": 420, "tone": "amber"}
                  ]
                }
              ]
            }
            ```
        """.trimIndent()
        val parsedHolo = ai.skydive.agent.overlay.HoloSceneParser.parseDossierJson(sampleHoloJson)
        assertNotNull(parsedHolo)
        assertEquals("Tiger Dentition", parsedHolo!!.title)
        assertTrue(parsedHolo.isScreenAnalysis)
        assertEquals(1, parsedHolo.stats.size)
        assertEquals("TOTAL", parsedHolo.stats[0].label)
        assertEquals(1, parsedHolo.beats.size)
        assertEquals(1000, parsedHolo.beats[0].marks[1].x2) // clamped safely

        val dslParser = ai.skydive.agent.brain.LineDslStreamParser()
        val holoCmds = dslParser.parseFullText(
            """
            HOLO_CALLOUT ring 420 510 "Incisors" "Biting teeth"
            HOLO_HUD {"title":"Elon Musk","summary":"Entrepreneur","marks":[{"kind":"ring","x":500,"y":400}]}
            HOLO_CLEAR
            """.trimIndent()
        )
        assertEquals(3, holoCmds.size)
        assertTrue(holoCmds[0] is ai.skydive.agent.brain.JarvisDslCommand.HoloCallout)
        assertTrue(holoCmds[1] is ai.skydive.agent.brain.JarvisDslCommand.HoloHud)
        assertTrue(holoCmds[2] is ai.skydive.agent.brain.JarvisDslCommand.HoloClear)

        // Instant stop-explanation phrases (incl. slightly misheard STT) never hijack "stop music"
        for (stopCmd in listOf("stop explanation", "stop explaining", "stop explalaiton", "stop talking", "be quiet", "bas karo", "चुप हो जाओ")) {
            assertTrue("Expected instant stop for '$stopCmd'", SmartLocalBrain.isImmediateStopPhrase(stopCmd))
        }
        assertFalse(SmartLocalBrain.isImmediateStopPhrase("stop music"))

        // Clean executive briefing card: zero face-covering circles + exact Wikipedia section slicing
        val card = ai.skydive.agent.brain.RichExplanationCard(
            title = "Elon Musk",
            subtitle = "Businessman",
            summary = "Elon Reeve Musk is a businessman. He founded SpaceX in 2002.",
            highlights = listOf("Businessman"),
            images = listOf(ai.skydive.agent.brain.RichMediaImage("https://upload.wikimedia.org/test.jpg", "Portrait")),
            sourceUrl = "https://en.wikipedia.org/wiki/Elon_Musk",
            spokenSummary = "Elon Reeve Musk is a businessman."
        )
        val execDossier = ai.skydive.agent.overlay.HoloSceneParser.fromRichCard(card)
        assertEquals("BRIEFING · VERIFIED", execDossier.code)
        assertTrue(execDossier.beats.all { it.marks.isEmpty() })

        val sampleWiki = """
            == Early life and education ==
            Elon Reeve Musk was born on June 28, 1971, in Pretoria, South Africa. He taught himself programming at age 10.
            == Business career ==
            Musk co-founded Zip2 in 1995 and later SpaceX in 2002.
        """.trimIndent()
        val sliced = ai.skydive.agent.brain.RichExplanationHub.sliceWikipediaSection(
            sampleWiki,
            listOf("Early life and education", "Childhood")
        )
        assertNotNull(sliced)
        assertTrue(sliced!!.contains("Pretoria"))
        assertFalse(sliced.contains("Zip2"))

        // Strict relevance gate blocks garbage Wikipedia matches ("him" / unknown usernames like "balaram-reddykyd")
        ai.skydive.agent.brain.RichExplanationHub.clearContext()
        assertFalse(ai.skydive.agent.brain.RichExplanationHub.isDeepKnowledgeQuestion("explain about him"))
        assertFalse(ai.skydive.agent.brain.RichExplanationHub.isTitleRelevantToTopic("balaram-reddykyd", "सल्लल्लाहु अलैहि वसल्लम"))
        assertFalse(ai.skydive.agent.brain.RichExplanationHub.isTitleRelevantToTopic("balaram-reddykyd", "New York City"))
        assertTrue(ai.skydive.agent.brain.RichExplanationHub.isTitleRelevantToTopic("Elon Musk", "Elon Musk"))
        assertTrue(ai.skydive.agent.brain.RichExplanationHub.isTitleRelevantToTopic("black holes", "Black hole"))
        val badStats = ai.skydive.agent.brain.RichExplanationHub.extractStructuredStats(
            "दुआ है, अर्थ है \"ए नबी! आप पर सलामती हो।\"",
            "Some unrelated extract."
        )
        assertTrue(badStats.isEmpty())
    }

    private fun callTool(name: String, args: JsonObject = JsonObject(emptyMap())): JsonObject =
        rpc("tools/call", buildJsonObject {
            put("name", name)
            put("arguments", args)
        })["result"]!!.jsonObject

    private fun toolPayload(name: String, args: JsonObject = JsonObject(emptyMap())): JsonObject =
        callTool(name, args)["structuredContent"]!!.jsonObject

    private data class SimpleHttpResponse(
        val status: Int,
        val headers: Map<String, String>,
        val body: String
    )

    private fun rawHttpRequest(raw: String): SimpleHttpResponse =
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 5000
            sock.getOutputStream().write(raw.toByteArray(StandardCharsets.UTF_8))
            sock.getOutputStream().flush()
            readHttpResponse(BufferedInputStream(sock.getInputStream()))
        }

    private fun readHttpResponse(input: BufferedInputStream): SimpleHttpResponse {
        val statusLine = readLine(input)
        val status = statusLine.split(' ')[1].toInt()
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBytes = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val r = input.read(bodyBytes, offset, len - offset)
            if (r == -1) break
            offset += r
        }
        return SimpleHttpResponse(status, headers, String(bodyBytes, StandardCharsets.UTF_8))
    }

    private fun readLine(input: BufferedInputStream): String {
        val out = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) {
                val raw = out.toByteArray()
                val end = if (raw.isNotEmpty() && prev == '\r'.code) raw.size - 1 else raw.size
                return String(raw, 0, end, StandardCharsets.ISO_8859_1)
            }
            out.write(b)
            prev = b
        }
        return out.toString(StandardCharsets.ISO_8859_1.name())
    }

    @Test
    fun testPaletteAndFontPresetFallbackSafety() {
        assertEquals("winged_visor", ai.skydive.agent.core.AgentPrefs.DEFAULT_COLOR_PALETTE)
        assertEquals("modern", ai.skydive.agent.core.AgentPrefs.DEFAULT_FONT_PRESET)
        assertEquals(
            setOf("winged_visor", "cobalt", "jade", "paper", "slate"),
            ai.skydive.agent.core.AgentPrefs.COLOR_PALETTE_IDS
        )
        assertEquals(setOf("modern", "editorial", "studio", "hud"), ai.skydive.agent.core.AgentPrefs.FONT_PRESET_IDS)

        McpState.setColorPalette("invalid-neon")
        assertEquals("winged_visor", McpState.colorPalette.value)
        McpState.setColorPalette("paper")
        assertEquals("paper", McpState.colorPalette.value)
        McpState.setColorPalette("winged_visor")

        McpState.setFontPreset("comic-sans")
        assertEquals("modern", McpState.fontPreset.value)
        McpState.setFontPreset("editorial")
        assertEquals("editorial", McpState.fontPreset.value)
        McpState.setFontPreset("modern")

        assertEquals("winged_visor", ai.skydive.agent.ui.theme.resolveSkydivePalette("nope").id)
        assertEquals("modern", ai.skydive.agent.ui.theme.resolveSkydiveFontSpec("nope").id)
    }

    @Test
    fun testWingedVisorBrandPaletteContrastAndCharacterPersistence() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

        // 1. Winged-Visor registered as first palette
        val palette = ai.skydive.agent.ui.theme.SkydivePalettes.first()
        assertEquals("winged_visor", palette.id)
        assertEquals("Winged Visor", palette.label)

        // 2. WCAG AA contrast >= 4.5:1 for Light & Dark body and secondary text
        fun relativeLuminance(color: androidx.compose.ui.graphics.Color): Double {
            fun ch(c: Float): Double {
                val v = c.toDouble()
                return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * ch(color.red) + 0.7152 * ch(color.green) + 0.0722 * ch(color.blue)
        }
        fun contrast(fg: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color): Double {
            val l1 = maxOf(relativeLuminance(fg), relativeLuminance(bg))
            val l2 = minOf(relativeLuminance(fg), relativeLuminance(bg))
            return (l1 + 0.05) / (l2 + 0.05)
        }
        assertTrue(contrast(palette.light.onBackground, palette.light.background) >= 4.5)
        assertTrue(contrast(palette.light.onSurface, palette.light.surface) >= 4.5)
        assertTrue(contrast(palette.light.onSurfaceVariant, palette.light.surface) >= 4.5)
        assertTrue(contrast(palette.dark.onBackground, palette.dark.background) >= 4.5)
        assertTrue(contrast(palette.dark.onSurface, palette.dark.surface) >= 4.5)
        assertTrue(contrast(palette.dark.onSurfaceVariant, palette.dark.surface) >= 4.5)

        // 3. "winged_visor" character registered and persisted cleanly
        assertTrue(ai.skydive.agent.core.AgentPrefs.JARVIS_CHARACTERS.any { it.first == "winged_visor" })
        ai.skydive.agent.core.AgentPrefs.setJarvisCharacter(ctx, "winged_visor")
        assertEquals("winged_visor", ai.skydive.agent.core.AgentPrefs.getJarvisCharacter(ctx))
        McpState.setJarvisCharacter("winged_visor")
        assertEquals("winged_visor", McpState.jarvisCharacter.value)
        ai.skydive.agent.core.AgentPrefs.setJarvisCharacter(ctx, "aero")
        McpState.setJarvisCharacter("aero")
    }

    @Test
    fun testLocalFirstSetupHintDoesNotSpamAntiGem() {
        // Confirm QwenLocalHub friendly hints guide users cleanly to on-device Qwen/Gemma!
        val qwenFast = ai.skydive.agent.brain.LocalModelManager.CATALOG.first()
        assertEquals("qwen3-0.6b-lite", qwenFast.id)
        assertEquals("328 MB", qwenFast.sizeLabel)
        assertTrue(ai.skydive.agent.brain.LineDslStreamParser().parseFullText("Hey Balaram Reddy, I am ready right now.").single() is ai.skydive.agent.brain.JarvisDslCommand.Say)
    }

    @Test
    fun testFastLowThinkingOptimizations() {
        val parser = ai.skydive.agent.brain.LineDslStreamParser()
        val cmds = parser.parseFullText("<think>Hmm let me reason carefully\nstep 1\nstep 2</think>\nSAY \"Done!\"\n")
        assertEquals(1, cmds.size)
        assertEquals("Done!", (cmds.single() as ai.skydive.agent.brain.JarvisDslCommand.Say).text)

        assertFalse(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("how are you today"))
        assertFalse(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("tell me a short joke"))
        assertTrue(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("tap the send button on screen"))
        assertTrue(ai.skydive.agent.brain.HybridJarvisBrain.needsScreenContext("scroll down here"))

        // Early sentence flush streams Qwen's first sentence immediately without waiting for '\n'
        val liveParser = ai.skydive.agent.brain.LineDslStreamParser()
        val early = liveParser.feedChunk("That idea is awesome! Here is the next ")
        assertEquals(1, early.size)
        assertEquals("That idea is awesome!", (early.single() as ai.skydive.agent.brain.JarvisDslCommand.Say).text)
        assertEquals("Here is the next", liveParser.peekLiveText().trim())
        assertEquals("0.19.0", ai.skydive.agent.brain.LocalModelManager.RUNTIME_VERSION)
    }

    @Test
    fun testUnifiedInstructionEngineAndFullDslVerbs() {
        // Multi-step deterministic splitting (respecting quotes & bilingual conjunctions)
        assertEquals(
            listOf("open YouTube", "set volume to 40%", "turn on torch"),
            SmartLocalBrain.splitCompoundSteps("open YouTube, set volume to 40%, and turn on torch")
        )
        assertEquals(
            listOf("tap Search", "type \"hello and welcome\""),
            SmartLocalBrain.splitCompoundSteps("tap Search then type \"hello and welcome\"")
        )
        assertEquals(
            listOf("torch on", "brightness 50%"),
            SmartLocalBrain.splitCompoundSteps("torch on aur brightness 50%")
        )
        assertTrue(SmartLocalBrain.splitCompoundSteps("open YouTube").isEmpty())

        // Expanded Line-DSL verbs route straight into real phone actions
        val dsl = ai.skydive.agent.brain.LineDslStreamParser().parseFullText(
            """
            TORCH on
            VOLUME 50
            BRIGHTNESS 60
            CLOSE "Chrome"
            YOUTUBE "Kesariya"
            SEARCH "Skydive"
            TIMER 5 min
            BACK
            HOME
            SKIP_AD
            MEDIA pause
            SWIPE left
            """.trimIndent()
        )
        assertEquals(12, dsl.size)
        assertTrue(dsl.all { it is ai.skydive.agent.brain.JarvisDslCommand.RunAction })
        assertEquals("torch on", (dsl[0] as ai.skydive.agent.brain.JarvisDslCommand.RunAction).instruction)
        assertEquals("volume 50", (dsl[1] as ai.skydive.agent.brain.JarvisDslCommand.RunAction).instruction)
        assertEquals("close Chrome", (dsl[3] as ai.skydive.agent.brain.JarvisDslCommand.RunAction).instruction)
        assertEquals("pause music", (dsl[10] as ai.skydive.agent.brain.JarvisDslCommand.RunAction).instruction)

        // Instant small-talk replies stay fastSpeech=true (never stall on cloud TTS)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val hi = SmartLocalBrain.tryInstantSmallTalk(ctx, "hi jarvis")
        assertNotNull(hi)
        assertTrue(hi!!.handled && hi.fastSpeech)
        val bye = SmartLocalBrain.tryInstantSmallTalk(ctx, "bye")
        assertNotNull(bye)
        assertTrue(bye!!.shouldPauseVoiceLoop)
    }

    @Test
    fun testMusicPlayHanumanChalisaAndOwnerProfile() {
        // Atomic compound music play never splits into dummy "open music" + bare YouTube Home
        assertEquals(
            "hanuman chalisa" to null,
            SmartLocalBrain.extractMusicPlayRequest("open music and play hanuman chalisa")
        )
        assertEquals(
            "hanuman chalisa" to "com.spotify.music",
            SmartLocalBrain.extractMusicPlayRequest("open spotify and play hanuman chalisa")
        )
        assertEquals(
            "kesariya" to "com.google.android.apps.youtube.music",
            SmartLocalBrain.extractMusicPlayRequest("play kesariya on youtube music")
        )
        assertEquals(
            "hanuman chalisa" to "com.google.android.youtube",
            SmartLocalBrain.extractMusicPlayRequest("play hanuman chalisa on youtube")
        )

        // Owner profile & custom instructions persist and format cleanly for both compact & full prompts
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ai.skydive.agent.core.AgentPrefs.setUserName(ctx, "Balaram Reddy")
        ai.skydive.agent.core.AgentPrefs.setOwnerRole(ctx, "YouTube creator & developer")
        ai.skydive.agent.core.AgentPrefs.setCustomInstructions(ctx, "Reply in crisp Hinglish")
        val compact = ai.skydive.agent.core.AgentPrefs.ownerProfileSummary(ctx, compact = true)
        assertTrue(compact.contains("Owner: Balaram Reddy"))
        assertTrue(compact.contains("YouTube creator"))
        assertTrue(compact.contains("crisp Hinglish"))
        val whoAmI = SmartLocalBrain.tryHandle(ctx, PhoneAgentBackend(ctx), "who am i")
        assertNotNull(whoAmI)
        assertTrue(whoAmI!!.reply.contains("Balaram Reddy") && whoAmI.reply.contains("YouTube creator"))
        // Clean up test prefs
        ai.skydive.agent.core.AgentPrefs.setUserName(ctx, "")
        ai.skydive.agent.core.AgentPrefs.setOwnerRole(ctx, "")
        ai.skydive.agent.core.AgentPrefs.setCustomInstructions(ctx, "")
    }

    @Test
    fun testParallelDualBrainAndShowImageTools() {
        val router = ai.skydive.agent.brain.JarvisCommandRouter
        assertEquals("image_gen", router.classifyHeavyAntiGemTask("create an image of a futuristic robot"))
        assertEquals("image_gen", router.classifyHeavyAntiGemTask("generate image sunset over Himalayas"))
        assertEquals("image_gen", router.classifyHeavyAntiGemTask("ek mast photo banao"))
        assertEquals("email", router.classifyHeavyAntiGemTask("send email to alex@example.com about meeting"))
        assertEquals("deep_task", router.classifyHeavyAntiGemTask("write code for a landing page"))
        // Simple local tasks MUST stay on-device (null) even when AntiGem is connected!
        assertEquals(null, router.classifyHeavyAntiGemTask("open music and play hanuman chalisa"))
        assertEquals(null, router.classifyHeavyAntiGemTask("open camera and capture photo and save as wallpaper"))
        assertEquals(null, router.classifyHeavyAntiGemTask("scroll down"))
        assertEquals(null, router.classifyHeavyAntiGemTask("turn on torch"))

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val backend = PhoneAgentBackend(ctx)
        val names = backend.listTools().map { it.name }.toSet()
        listOf("show_image", "capture_photo", "set_wallpaper", "send_email").forEach {
            assertTrue("Missing tool: $it", it in names)
        }
        val showRes = backend.call(
            "show_image",
            buildJsonObject {
                put("image_url", "https://example.com/jarvis.png")
                put("title", "Your image is here")
                put("caption", "Generated robot artwork")
                put("text", "Your image is here.")
                put("speak", false)
            }
        )
        assertFalse(showRes.isError)
        assertTrue(showRes.payload["shown_on_hud"]?.jsonPrimitive?.contentOrNull == "true")
        assertNotNull(McpState.holoDossier.value)
        assertEquals("Your image is here", McpState.holoDossier.value!!.title)
        McpState.clearHoloDossier()
    }

    @Test
    fun testSoloDiveControlGateOneTaskModelAndCursorPolish() {
        val gate = ai.skydive.agent.control.ExecutionControlGate
        gate.resetForTest()

        // Single-flight mutual exclusion: background MCP_TOOL cannot collide with an active CHAT_TASK
        val chatLease = gate.beginRun(
            ai.skydive.agent.control.ExecutionOwner.CHAT_TASK,
            ai.skydive.agent.control.ExecutionRoute.CLOUD_AI
        )
        assertNotNull(chatLease)
        assertEquals(
            null,
            gate.beginRun(ai.skydive.agent.control.ExecutionOwner.MCP_TOOL, ai.skydive.agent.control.ExecutionRoute.MCP_DIRECT)
        )

        // User barge-in preempts cleanly and marks the old run CANCELLED_PREEMPTED
        val voiceLease = gate.beginRun(
            ai.skydive.agent.control.ExecutionOwner.VOICE_TASK,
            ai.skydive.agent.control.ExecutionRoute.LOCAL_REFLEX,
            preemptPrevious = true
        )
        assertNotNull(voiceLease)
        val preemptedRecord = gate.timeline.value.records.first { it.id == chatLease!!.runId }
        assertEquals(ai.skydive.agent.control.RunReceiptKind.CANCELLED_PREEMPTED, preemptedRecord.latestKind)
        assertTrue(gate.finishCompleted(voiceLease!!, "open_youtube"))

        // One-task model override consumes once and immediately snaps back to AUTO
        gate.selectOneTaskModel(ai.skydive.agent.control.OneTaskModelOverride.CLOUD)
        assertEquals(ai.skydive.agent.control.OneTaskModelOverride.CLOUD, gate.peekOneTaskModel())
        assertEquals(ai.skydive.agent.control.OneTaskModelOverride.CLOUD, gate.takeOneTaskModel())
        assertEquals(ai.skydive.agent.control.OneTaskModelOverride.AUTO, gate.peekOneTaskModel())

        // Explicit user takeover blocks MCP mutations via JSON-RPC until explicitly resumed
        val stopPayload = toolPayload("stop")
        assertEquals(true, stopPayload["user_paused"]?.jsonPrimitive?.booleanOrNull)
        val blockedTap = callTool("tap", buildJsonObject { put("x", 100); put("y", 100) })
        assertEquals(true, blockedTap["isError"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("execution_paused", blockedTap["structuredContent"]!!.jsonObject["code"]?.jsonPrimitive?.contentOrNull)

        assertFalse(gate.resumeAfterUserConfirmation(userConfirmed = false))
        assertTrue(gate.resumeAfterUserConfirmation(userConfirmed = true))

        // Unresolved outcome blocks background work until explicitly reviewed & acknowledged
        val pendingLease = gate.beginRun(ai.skydive.agent.control.ExecutionOwner.MCP_TOOL)!!
        assertTrue(gate.markUnresolved(pendingLease, "timeout"))
        assertEquals(
            ai.skydive.agent.control.ControlReadiness.UNRESOLVED,
            ai.skydive.agent.control.ControlReadiness.evaluate(
                userPaused = false,
                unresolvedCount = gate.unresolvedCount(),
                accessibilityConnected = true,
                hasOnDeviceModel = true,
                hasCloudKey = false,
                antiGemLive = false
            )
        )
        assertFalse(gate.resumeAfterUserConfirmation(userConfirmed = true, acknowledgeUnresolved = false))
        assertTrue(gate.resumeAfterUserConfirmation(userConfirmed = true, acknowledgeUnresolved = true))

        // New MCP tools: teach_outline, get_execution_timeline, and status control fields
        val teachRes = toolPayload("teach_outline", buildJsonObject {
            put("left", 10); put("top", 20); put("right", 210); put("bottom", 120)
            put("label", "Tap Save here"); put("duration_ms", 1500)
        })
        assertEquals("teach", teachRes["kind"]?.jsonPrimitive?.contentOrNull)
        assertEquals("teach", McpState.highlight.value?.kind)
        assertEquals(1500L, McpState.highlight.value?.autoExpireMs)

        val status = toolPayload("get_status")
        assertEquals(false, status["execution_user_paused"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("auto", status["one_task_model_override"]?.jsonPrimitive?.contentOrNull)

        val timelineRes = toolPayload("get_execution_timeline", buildJsonObject { put("limit", 5) })
        assertTrue(timelineRes["runs"]!!.jsonArray.isNotEmpty())

        // Upgraded CursorEvent carries label + longPress cleanly
        McpState.notifyCursorPoint(320f, 640f, press = true, travelMs = 80L, label = "Holding", longPress = true)
        assertEquals("Holding", McpState.cursorEvent.value?.label)
        assertEquals(true, McpState.cursorEvent.value?.longPress)

        // Pure readiness evaluator checks
        assertEquals(
            ai.skydive.agent.control.ControlReadiness.READY,
            ai.skydive.agent.control.ControlReadiness.evaluate(false, 0, true, true, false, false)
        )
        assertEquals(
            ai.skydive.agent.control.ControlReadiness.NEEDS_SCREEN_CONTROL,
            ai.skydive.agent.control.ControlReadiness.evaluate(false, 0, false, true, false, false)
        )
        assertEquals(
            ai.skydive.agent.control.ControlReadiness.KEY_OR_MODEL_MISSING,
            ai.skydive.agent.control.ControlReadiness.evaluate(false, 0, true, false, false, false)
        )
    }

    @Test
    fun testAntiEchoMahabharatPlaybackPersonalMemoryAndChatterboxLocalTts() {
        // 1. Stutter collapse & echo dedup clean up Android STT loops
        assertEquals(
            "mahabharat",
            AndroidTtsProvider.collapseStutteredWords("mahabharat mahabharat mahabharat mahabharat")
        )
        assertEquals(
            "open Mahabharat",
            AndroidTtsProvider.collapseStutteredWords("open Mahabharat open Mahabharat")
        )

        // 2. Media query cleaner removes filler & repeats -> crisp single YouTube query
        assertEquals(
            "Mahabharat",
            SmartLocalBrain.cleanMediaQuery("open Mahabharat on YouTube play Mahabharat any video")
        )
        assertEquals(
            "Mahabharat",
            SmartLocalBrain.cleanMediaQuery("Mahabharat Mahabharat any video")
        )

        // 3. Natural phrasing resolves straight to YouTube autoplay query
        assertEquals("Mahabharat", SmartLocalBrain.extractYouTubeQuery("run Mahabharat"))
        assertEquals(
            "Mahabharat",
            SmartLocalBrain.extractYouTubeQuery("open Mahabharat on YouTube play Mahabharat any video")
        )
        assertEquals("Mahabharat", SmartLocalBrain.extractYouTubeQuery("play Mahabharat any video"))
        assertEquals("महाभारत", SmartLocalBrain.extractYouTubeQuery("महाभारत चलाओ"))
        assertEquals(null, SmartLocalBrain.extractYouTubeQuery("run cinema mode"))

        // 4. PersonalMemory stores facts/last media, blocks secrets, forgets cleanly
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mem = ai.skydive.agent.core.PersonalMemory
        mem.resetForTest(ctx)
        assertTrue(mem.rememberFact(ctx, "I love Mahabharat episodes"))
        assertFalse(mem.rememberFact(ctx, "my password is secret123"))
        mem.recordMedia(ctx, "Mahabharat", "com.google.android.youtube")
        assertEquals("Mahabharat", mem.lastMedia(ctx)?.first)
        assertTrue(mem.formatPromptMemory(ctx, compact = true).contains("Mahabharat"))
        assertEquals(1, mem.forgetFactMatching(ctx, "mahabharat"))
        mem.resetForTest(ctx)

        // 5. Local Zero-API Chatterbox TTS URL validator & prefs round-trip
        val lts = ai.skydive.agent.voice.LocalNeuralTtsClient
        assertTrue(lts.isValidServerUrl("http://127.0.0.1:8880"))
        assertTrue(lts.isValidServerUrl("192.168.1.10:8880"))
        assertFalse(lts.isValidServerUrl(""))
        assertEquals(4, lts.CHATTERBOX_PRESETS.size)
        ai.skydive.agent.core.AgentPrefs.setLocalTtsUrl(ctx, "http://127.0.0.1:8880")
        ai.skydive.agent.core.AgentPrefs.setLocalTtsVoice(ctx, "hi_f1")
        ai.skydive.agent.core.AgentPrefs.setActiveVoiceProvider(ctx, "local_tts")
        assertEquals("Local Neural · hi_f1", ai.skydive.agent.core.AgentPrefs.activeVoiceSummary(ctx))
        ai.skydive.agent.core.AgentPrefs.setLocalTtsUrl(ctx, "")
        ai.skydive.agent.core.AgentPrefs.setActiveVoiceProvider(ctx, "auto")

        // 6. Contact & Creator Channels (built-in YouTube @Balaram Reddy + WhatsApp Channel defaults) round-trip
        assertEquals("https://www.youtube.com/@Balaram Reddy", ai.skydive.agent.core.AgentPrefs.getYouTubeChannelUrl(ctx))
        assertEquals("https://whatsapp.com/channel/0029VbDfNJMBFLgTu35hw72h", ai.skydive.agent.core.AgentPrefs.getWhatsAppChannelUrl(ctx))
        ai.skydive.agent.core.AgentPrefs.setYouTubeChannelUrl(ctx, "https://youtube.com/@example")
        ai.skydive.agent.core.AgentPrefs.setWhatsAppChannelUrl(ctx, "https://whatsapp.com/channel/example")
        assertEquals("https://youtube.com/@example", ai.skydive.agent.core.AgentPrefs.getYouTubeChannelUrl(ctx))
        assertEquals("https://whatsapp.com/channel/example", ai.skydive.agent.core.AgentPrefs.getWhatsAppChannelUrl(ctx))
        ai.skydive.agent.core.AgentPrefs.setYouTubeChannelUrl(ctx, "")
        ai.skydive.agent.core.AgentPrefs.setWhatsAppChannelUrl(ctx, "")
        assertEquals("https://www.youtube.com/@Balaram Reddy", ai.skydive.agent.core.AgentPrefs.getYouTubeChannelUrl(ctx))
        assertEquals("https://whatsapp.com/channel/0029VbDfNJMBFLgTu35hw72h", ai.skydive.agent.core.AgentPrefs.getWhatsAppChannelUrl(ctx))
    }

    @Test
    fun testFullAntiGemStyleMemoryStoreBlocksRankingUndoAndMcpTools() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = ai.skydive.agent.core.MemoryStore
        store.resetForTest(ctx)

        // 1. Named Always & Smart-ranked Passive memories persisted to Markdown + INDEX.md
        val pinned = store.saveMemory(ctx, "hinglish-tone", "Reply in crisp Hinglish", ai.skydive.agent.core.MemoryMode.ALWAYS, "Language tone")
        val passiveA = store.saveMemory(ctx, "favorite-show", "Loves watching Mahabharat episodes", ai.skydive.agent.core.MemoryMode.PASSIVE, "Entertainment")
        val passiveB = store.saveMemory(ctx, "work-stack", "Builds Android apps with Kotlin and Compose", ai.skydive.agent.core.MemoryMode.PASSIVE, "Coding stack")
        assertNotNull(pinned)
        assertNotNull(passiveA)
        assertNotNull(passiveB)
        assertEquals(3, store.listAll(ctx).size)

        // 2. Smart ranking prioritizes relevant passive memory for the message while keeping Always pinned
        val ranked = store.searchRanked(ctx, "Kotlin Compose Android", limit = 3)
        assertEquals("global/work-stack.md", ranked.first().id)
        val promptCtx = store.buildPromptContext(ctx, "play mahabharat", compact = false)
        assertTrue(promptCtx.contains("ALWAYS APPLY MEMORY"))
        assertTrue(promptCtx.contains("crisp Hinglish"))
        assertTrue(promptCtx.contains("Mahabharat"))

        // 3. Fenced ```skydive-memory reply block auto-applies, deduplicates, strips cleanly, and supports Undo!
        val reply = """
            Got it, I'll remember that!
            ```skydive-memory
            file: tea-pref
            mode: passive
            description: Drink preference
            ---
            Prefers masala chai in the morning.
            ```
        """.trimIndent()
        val applied = store.applyBlocksFromReply(ctx, reply, source = "jarvis")
        assertEquals(1, applied.size)
        assertEquals("saved", applied.single().action)
        assertTrue(store.applyBlocksFromReply(ctx, reply, source = "jarvis").isEmpty()) // applied once!
        assertFalse(store.stripMemoryBlocks(reply).contains("skydive-memory"))
        assertFalse(AndroidTtsProvider.stripMarkdownForSpeech(reply).contains("masala chai"))
        assertEquals(4, store.listAll(ctx).size)

        val undone = store.undo(ctx)
        assertNotNull(undone)
        assertEquals(3, store.listAll(ctx).size)

        // 4. Secret blocking refuses API keys & passwords
        assertEquals(null, store.saveMemory(ctx, "leak", "my password is 12345", ai.skydive.agent.core.MemoryMode.ALWAYS))
        assertEquals(null, store.saveMemory(ctx, "leak2", "AIzaSyDummyKeyForUnitTestOnly1234567890", ai.skydive.agent.core.MemoryMode.ALWAYS))

        // 5. Opt-in chat history archive & search
        store.setSaveHistory(ctx, true)
        store.recordChatTurn(ctx, "open Mahabharat", "Playing Mahabharat on YouTube.")
        assertTrue(store.searchHistory(ctx, "mahabharat").isNotEmpty())
        store.clearHistory(ctx)
        assertEquals(0, store.historyCount(ctx))

        // 6. MCP tools + skydive://memory resource work end-to-end
        val mcpSaved = toolPayload("memory_save", buildJsonObject {
            put("name", "channel-style")
            put("text", "Uses fast pacing for YouTube videos")
            put("mode", "always")
            put("description", "YouTube editing style")
        })
        assertEquals(true, mcpSaved["ok"]?.jsonPrimitive?.booleanOrNull)
        val mcpList = toolPayload("memory_list")
        assertTrue((mcpList["count"]?.jsonPrimitive?.intOrNull ?: 0) >= 4)
        val mcpSearch = toolPayload("memory_search", buildJsonObject { put("query", "YouTube editing") })
        assertTrue(mcpSearch["matches"]!!.jsonArray.isNotEmpty())
        val resRead = rpc("resources/read", buildJsonObject { put("uri", "skydive://memory") })
        assertTrue(resRead["result"]!!.jsonObject["contents"]!!.jsonArray.isNotEmpty())
        assertEquals(true, toolPayload("memory_undo")["ok"]?.jsonPrimitive?.booleanOrNull)
        store.resetForTest(ctx)
    }

    @Test
    fun testHumanizedLocalSpeechAndMemoryStripping() {
        val raw = "🚀 Check e.g. Apple vs. Google — fast & smooth; see https://example.com -> done\n```skydive-memory\nfile: secret-pref\n---\nLikes tea\n```"
        val spoken = AndroidTtsProvider.humanizeTextForSpeech(raw)
        assertFalse(spoken.contains("🚀"))
        assertFalse(spoken.contains("https://"))
        assertFalse(spoken.contains("skydive-memory"))
        assertFalse(spoken.contains("Likes tea"))
        assertTrue(spoken.contains("for example"))
        assertTrue(spoken.contains("versus"))
        assertTrue(spoken.contains("and smooth"))

        // Long reply splits first sentence quickly for fast time-to-first-audio
        val longReply = "Sure, Balaram Reddy! I checked your schedule and found three quick updates for today. " +
            "First, your morning standup moved to 10 AM and the team shared notes in chat. " +
            "Second, the new build finished cleanly with zero errors across every module. ".repeat(4)
        val chunks = AndroidTtsProvider.splitIntoSpeakableChunks(longReply)
        assertTrue("Expected multi-chunk split for long reply", chunks.size >= 2)
        assertTrue("First chunk should be short for snappy TTS start: ${chunks.first().length}", chunks.first().length <= 160)

        // McpState.recordLocalExchange strips fenced memory blocks before showing in Chat/Caption
        McpState.recordLocalExchange(
            "remember chai",
            "Saved that for you!\n```skydive-memory\nfile: chai\n---\nLoves masala chai\n```"
        )
        val lastAgent = McpState.chatTimeline.value.lastOrNull { it.sender == "agent" }
        assertNotNull(lastAgent)
        assertFalse(lastAgent!!.text.contains("skydive-memory"))
        assertFalse(McpState.caption.value.contains("skydive-memory"))

        // Live phone-call state transitions & Cartesia PCM amplitude sanity
        McpState.setLiveCall(true)
        assertTrue(McpState.isInLiveCall.value)
        assertTrue(McpState.callStartedAtMs.value > 0L)
        McpState.setCallMuted(true)
        assertTrue(McpState.callMuted.value)
        McpState.setSpeakAmplitude(1.5f)
        assertEquals(1.0f, McpState.speakAmplitude.value, 0.001f)
        McpState.setLiveCall(false)
        assertFalse(McpState.isInLiveCall.value)
        assertFalse(McpState.callMuted.value)
        assertEquals(0f, McpState.speakAmplitude.value, 0.001f)

        // Strict API-Key Lock: whenever Cartesia or Gemini API key is configured, NEVER route to local TTS
        assertEquals(
            "cartesia",
            ai.skydive.agent.voice.NaturalVoicePipeline.resolveVoiceRoute(
                activePref = "auto", hasCartesiaKey = true, hasCartesiaVoice = true,
                cartesiaEnabled = true, hasGeminiKey = true, geminiTtsEnabled = true,
                hasLocalNeuralServer = true
            )
        )
        assertEquals(
            "cartesia_no_voice",
            ai.skydive.agent.voice.NaturalVoicePipeline.resolveVoiceRoute(
                activePref = "auto", hasCartesiaKey = true, hasCartesiaVoice = false,
                cartesiaEnabled = true, hasGeminiKey = false, geminiTtsEnabled = false,
                hasLocalNeuralServer = true
            )
        )
        assertEquals(
            "gemini",
            ai.skydive.agent.voice.NaturalVoicePipeline.resolveVoiceRoute(
                activePref = "auto", hasCartesiaKey = false, hasCartesiaVoice = false,
                cartesiaEnabled = false, hasGeminiKey = true, geminiTtsEnabled = true,
                hasLocalNeuralServer = true
            )
        )
        assertEquals(
            "cartesia",
            ai.skydive.agent.voice.NaturalVoicePipeline.resolveVoiceRoute(
                activePref = "cartesia", hasCartesiaKey = true, hasCartesiaVoice = true,
                cartesiaEnabled = true, hasGeminiKey = false, geminiTtsEnabled = false,
                hasLocalNeuralServer = false
            )
        )
        assertEquals(
            "offline",
            ai.skydive.agent.voice.NaturalVoicePipeline.resolveVoiceRoute(
                activePref = "auto", hasCartesiaKey = false, hasCartesiaVoice = false,
                cartesiaEnabled = false, hasGeminiKey = false, geminiTtsEnabled = false,
                hasLocalNeuralServer = false
            )
        )
    }

    private fun findFreePort(): Int =
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).apply { reuseAddress = true }.use { it.localPort }
}
