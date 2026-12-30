package ai.skydive.agent.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class McpToolDefinition(
    val name: String,
    val description: String,
    val inputSchema: JsonObject
)

data class McpToolCallResult(
    val payload: JsonObject,
    val isError: Boolean = false
)

data class McpResourceDefinition(
    val uri: String,
    val name: String,
    val description: String,
    val mimeType: String = "application/json"
)

data class McpPromptArgument(
    val name: String,
    val description: String,
    val required: Boolean = false
)

data class McpPromptDefinition(
    val name: String,
    val description: String,
    val arguments: List<McpPromptArgument> = emptyList()
)

data class McpPromptMessage(
    val role: String, // "user" or "assistant"
    val text: String
)

class ToolError(message: String, val code: String = "tool_error") : RuntimeException(message)

interface McpBackend {
    fun listTools(): List<McpToolDefinition>
    fun call(name: String, arguments: JsonObject): McpToolCallResult
    fun listResources(): List<McpResourceDefinition>
    fun readResource(uri: String): String
    fun listPrompts(): List<McpPromptDefinition> = emptyList()
    fun getPrompt(name: String, arguments: JsonObject): List<McpPromptMessage> =
        throw ToolError("Unknown prompt: $name", "prompt_not_found")
}

/**
 * Dependency-free loopback-only Streamable HTTP MCP Server (JSON-RPC 2.0, 2025-06-18).
 * - Binds strictly to 127.0.0.1:<port>
 * - Supports HTTP/1.1 Keep-Alive (up to 500 sequential requests per socket when Connection != close)
 * - Silently closes idle keep-alive sockets on SocketTimeoutException (never emits bogus HTTP 400)
 * - Always closes sockets (keepAlive = false) on 401/403
 * - Wires tools, resources, AND prompts (prompts/list, prompts/get)
 * - Adds X-Skydive-Latency-Ms header on every response
 */
class McpServer(
    private val port: Int,
    private val expectedToken: String,
    private val backend: McpBackend,
    private val onAgentConnected: (String) -> Unit = {},
    private val onAgentDisconnected: (String) -> Unit = {},
    private val onRequestLatency: (Long) -> Unit = {},
    private val onLog: (String) -> Unit = {}
) {

    companion object {
        const val PROTOCOL_VERSION = "2025-06-18"
        val SUPPORTED_PROTOCOLS = setOf("2025-03-26", "2025-06-18", "2025-11-25")
        const val SERVER_NAME = "skydive-phone"
        const val SERVER_VERSION = "3.5.0"
        const val SERVER_INSTRUCTIONS = "JARVIS AI Android phone agent (UI tree, ordinal select_screen_item, cross-script EN/HI tap_text, 0-1000 tap_normalized, 3-pass draw_visual_ink, OCR, macros, notifications, torch, timers, 1-tap safe comms)."

        private const val MAX_BODY_BYTES = 8 * 1024 * 1024
        private const val MAX_HEADER_LINE_BYTES = 16 * 1024
        private const val MAX_HEADER_COUNT = 128
        private const val KEEP_ALIVE_TIMEOUT_MS = 45_000
        private const val BUSY_KEEP_ALIVE_TIMEOUT_MS = 10_000
        private const val MAX_KEEP_ALIVE_REQUESTS = 500
        private const val MAX_CONCURRENT_WORKERS = 64
        private const val LOOPBACK_IP = "127.0.0.1"
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val expectedTokenBytes = expectedToken.toByteArray(StandardCharsets.UTF_8)
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null
    private val workerSeq = AtomicInteger(0)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val activeSessions = ConcurrentHashMap<String, Long>()
    // JSON-RPC numeric 7 and string "7" are distinct requests, even in one session.
    private data class RequestKey(val session: String?, val id: JsonElement)
    private val activeRequestThreads = ConcurrentHashMap<RequestKey, Thread>()
    private val cachedToolsResultJson: JsonObject by lazy {
        val toolsJson = buildJsonArray {
            for (tool in backend.listTools()) {
                add(
                    buildJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("inputSchema", tool.inputSchema)
                    }
                )
            }
        }
        buildJsonObject { put("tools", toolsJson) }
    }

    // Only the JSON-RPC id changes between tools/list calls. Reuse the full UTF-8
    // schema payload directly on the socket while keeping normal JSON objects for batches.
    private val toolsResponseTail by lazy {
        (cachedToolsResultJson.toString() + "}").toByteArray(StandardCharsets.UTF_8)
    }

    @Synchronized
    fun start() {
        if (running.get()) return
        val bindAddress = InetAddress.getByName(LOOPBACK_IP)
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindAddress, port), 64)
        }
        serverSocket = ss
        workerPool = ThreadPoolExecutor(
            4,
            MAX_CONCURRENT_WORKERS,
            30L,
            TimeUnit.SECONDS,
            SynchronousQueue()
        ) { runnable ->
            Thread(runnable, "SkydiveMcpWorker-${workerSeq.incrementAndGet()}").apply {
                isDaemon = true
            }
        }
        running.set(true)

        acceptThread = Thread({
            onLog("Ready for local connection")
            while (running.get() && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    val pool = workerPool
                    if (pool == null || !running.get()) {
                        runCatching { client.close() }
                        continue
                    }
                    client.tcpNoDelay = true
                    client.soTimeout = if (activeSockets.size >= 16) BUSY_KEEP_ALIVE_TIMEOUT_MS else KEEP_ALIVE_TIMEOUT_MS
                    activeSockets.add(client)
                    try {
                        pool.execute {
                            try {
                                handleClient(client)
                            } finally {
                                activeSockets.remove(client)
                                runCatching { client.close() }
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        activeSockets.remove(client)
                        runCatching {
                            writeJsonResponse(
                                output = client.getOutputStream(),
                                statusCode = 503,
                                statusText = "Service Unavailable",
                                body = """{"error":"Too many concurrent connections — please retry shortly"}""",
                                keepAlive = false,
                                latencyMs = 0L
                            )
                        }
                        runCatching { client.close() }
                    }
                } catch (_: SocketException) {
                    if (!running.get()) break
                } catch (e: IOException) {
                    if (running.get()) {
                        onLog("Connection listener hiccup: ${e.message}")
                    }
                }
            }
        }, "SkydiveMcpAccept").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null

        for (sock in activeSockets) {
            runCatching { sock.close() }
        }
        activeSockets.clear()

        workerPool?.let { pool ->
            pool.shutdownNow()
            // Sockets are closed above. Never block Android’s main thread waiting for workers.
        }
        workerPool = null
        activeSessions.clear()
        activeRequestThreads.clear()
        acceptThread?.interrupt()
        acceptThread = null
        onLog("Connection stopped")
    }

    fun isRunning(): Boolean = running.get()

    private fun handleClient(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream(), 16 * 1024)
        val output = socket.getOutputStream()
        var handledRequests = 0

        try {
            while (running.get() && !socket.isClosed && handledRequests < MAX_KEEP_ALIVE_REQUESTS) {
                val request = try {
                    readHttpRequest(input, output)
                } catch (_: SocketTimeoutException) {
                    break
                } catch (_: EOFException) {
                    break
                } catch (e: PayloadTooLargeException) {
                    writeJsonResponse(
                        output = output,
                        statusCode = 413,
                        statusText = "Payload Too Large",
                        body = """{"error":"${escapeJson(e.message ?: "Request body exceeds 8 MB limit")}"}""",
                        keepAlive = false,
                        latencyMs = 0L
                    )
                    break
                } catch (e: BadRequestException) {
                    writeJsonResponse(
                        output = output,
                        statusCode = 400,
                        statusText = "Bad Request",
                        body = """{"error":"${escapeJson(e.message ?: "Malformed HTTP request")}"}""",
                        keepAlive = false,
                        latencyMs = 0L
                    )
                    break
                } ?: break

                val startedNs = System.nanoTime()
                handledRequests++
                val connectionHeader = request.headers["connection"]?.lowercase(Locale.US).orEmpty()
                val clientAllowsKeepAlive = !connectionHeader.contains("close") &&
                    (request.httpVersion.equals("HTTP/1.1", ignoreCase = true) || connectionHeader.contains("keep-alive"))
                val keepAlive = clientAllowsKeepAlive && running.get() && handledRequests < MAX_KEEP_ALIVE_REQUESTS

                val origin = request.headers["origin"]
                if (!isAllowedLocalOrigin(origin)) {
                    writeJsonResponse(
                        output = output,
                        statusCode = 403,
                        statusText = "Forbidden",
                        body = """{"error":"Forbidden Origin header"}""",
                        keepAlive = false,
                        latencyMs = elapsedMs(startedNs)
                    )
                    break
                }

                if (request.method.equals("OPTIONS", ignoreCase = true)) {
                    writeCorsPreflight(output, origin, keepAlive = keepAlive, latencyMs = elapsedMs(startedNs))
                    if (!keepAlive) break
                    continue
                }

                if (!isAuthorized(request.headers)) {
                    writeJsonResponse(
                        output = output,
                        statusCode = 401,
                        statusText = "Unauthorized",
                        body = """{"error":"Invalid or missing Authorization Bearer token"}""",
                        keepAlive = false,
                        extraHeaders = mapOf("WWW-Authenticate" to "Bearer realm=\"skydive-phone\""),
                        latencyMs = elapsedMs(startedNs)
                    )
                    break
                }

                val path = request.path.substringBefore('?')
                if (path == "/health" && request.method.equals("GET", ignoreCase = true)) {
                    writeJsonResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        body = """{"ok":true,"server":"$SERVER_NAME","protocol":"$PROTOCOL_VERSION"}""",
                        keepAlive = keepAlive,
                        origin = origin,
                        latencyMs = elapsedMs(startedNs)
                    )
                    if (!keepAlive) break
                    continue
                }

                if (path != "/mcp") {
                    writeJsonResponse(
                        output = output,
                        statusCode = 404,
                        statusText = "Not Found",
                        body = """{"error":"Not Found. Use POST /mcp"}""",
                        keepAlive = keepAlive,
                        origin = origin,
                        latencyMs = elapsedMs(startedNs)
                    )
                    if (!keepAlive) break
                    continue
                }

                if (request.method.equals("DELETE", ignoreCase = true)) {
                    val sid = request.headers["mcp-session-id"]?.trim()
                    val removed = !sid.isNullOrEmpty() && activeSessions.remove(sid) != null
                    if (removed && activeSessions.isEmpty()) {
                        onAgentDisconnected("session_closed")
                    }
                    writeJsonResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        body = """{"ok":true,"session_closed":true}""",
                        keepAlive = false,
                        origin = origin,
                        latencyMs = elapsedMs(startedNs)
                    )
                    break
                }

                if (!request.method.equals("POST", ignoreCase = true)) {
                    writeJsonResponse(
                        output = output,
                        statusCode = 405,
                        statusText = "Method Not Allowed",
                        body = """{"error":"Method Not Allowed. Use POST /mcp"}""",
                        keepAlive = keepAlive,
                        origin = origin,
                        extraHeaders = mapOf("Allow" to "POST, DELETE, OPTIONS"),
                        latencyMs = elapsedMs(startedNs)
                    )
                    if (!keepAlive) break
                    continue
                }

                val rpcOutcome = handleJsonRpcPayload(request.body, request.headers["mcp-session-id"]?.trim())
                val latencyMs = elapsedMs(startedNs)
                // Do not let long-poll `wait_for_user_message` wait time pollute real RPC latency!
                if (!rpcOutcome.isLongPoll) {
                    onRequestLatency(latencyMs)
                }
                val echoedProto = request.headers["mcp-protocol-version"]?.trim()
                    ?.takeIf { it in SUPPORTED_PROTOCOLS } ?: PROTOCOL_VERSION
                val extraHeaders = buildMap {
                    put("MCP-Protocol-Version", echoedProto)
                    if (rpcOutcome.sessionId != null) {
                        put("Mcp-Session-Id", rpcOutcome.sessionId)
                    }
                }
                if (rpcOutcome.body == null) {
                    writeEmptyAccepted(output, keepAlive = keepAlive, origin = origin, extraHeaders = extraHeaders, latencyMs = latencyMs)
                } else if (rpcOutcome.toolsListId != null) {
                    writeRawResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        body = """{"jsonrpc":"2.0","id":${rpcOutcome.toolsListId},"result":""",
                        includeJsonContentType = true,
                        keepAlive = keepAlive,
                        origin = origin,
                        extraHeaders = extraHeaders,
                        latencyMs = latencyMs,
                        bodyTail = toolsResponseTail
                    )
                } else {
                    writeJsonResponse(
                        output = output,
                        statusCode = 200,
                        statusText = "OK",
                        body = rpcOutcome.body.toString(),
                        keepAlive = keepAlive,
                        origin = origin,
                        extraHeaders = extraHeaders,
                        latencyMs = latencyMs
                    )
                }

                if (!keepAlive) break
            }
        } catch (_: SocketTimeoutException) {
            // Silent close on idle keep-alive timeout
        } catch (_: SocketException) {
            // Peer reset or server shutdown
        } catch (e: Exception) {
            runCatching {
                writeJsonResponse(
                    output = output,
                    statusCode = 500,
                    statusText = "Internal Server Error",
                    body = """{"error":"${escapeJson(e.message ?: "Request handling error")}"}""",
                    keepAlive = false,
                    latencyMs = 0L
                )
            }
        }
    }

    private data class RpcOutcome(
        val body: JsonElement?,
        val sessionId: String? = null,
        val isLongPoll: Boolean = false,
        val toolsListId: JsonElement? = null
    )

    private fun handleJsonRpcPayload(rawBody: String, incomingSessionId: String?): RpcOutcome {
        if (rawBody.isBlank()) {
            return RpcOutcome(jsonRpcError(JsonNull, -32700, "Empty request body"))
        }
        val element = try {
            json.parseToJsonElement(rawBody)
        } catch (e: Exception) {
            return RpcOutcome(jsonRpcError(JsonNull, -32700, "Parse error: ${e.message}"))
        }

        if (element is JsonArray) {
            if (element.isEmpty()) {
                return RpcOutcome(jsonRpcError(JsonNull, -32600, "Invalid Request: empty batch array"))
            }
            val responses = ArrayList<JsonElement>(element.size)
            var issuedSessionId: String? = incomingSessionId?.takeIf { it.isNotEmpty() }
            var anyLongPoll = false
            for (item in element) {
                if (item !is JsonObject) {
                    responses.add(jsonRpcError(JsonNull, -32600, "Invalid Request in batch"))
                    continue
                }
                val itemOutcome = handleJsonRpcObject(item, issuedSessionId)
                if (itemOutcome.sessionId != null) issuedSessionId = itemOutcome.sessionId
                if (itemOutcome.isLongPoll) anyLongPoll = true
                if (itemOutcome.body != null) responses.add(itemOutcome.body)
            }
            return if (responses.isEmpty()) {
                RpcOutcome(null, issuedSessionId, isLongPoll = anyLongPoll)
            } else {
                RpcOutcome(JsonArray(responses), issuedSessionId, isLongPoll = anyLongPoll)
            }
        }

        if (element !is JsonObject) {
            return RpcOutcome(jsonRpcError(JsonNull, -32600, "Invalid Request: expected JSON object or array"))
        }
        return handleJsonRpcObject(element, incomingSessionId?.takeIf { it.isNotEmpty() })
    }

    private fun handleJsonRpcObject(parsed: JsonObject, incomingSessionId: String?): RpcOutcome {

        val id: JsonElement? = parsed["id"]
        val method = parsed["method"]?.jsonPrimitive?.contentOrNull
            ?: return RpcOutcome(jsonRpcError(id ?: JsonNull, -32600, "Missing JSON-RPC method"))
        val params = parsed["params"] as? JsonObject ?: JsonObject(emptyMap())

        if (method == "notifications/initialized" || method == "notifications/cancelled") {
            if (method == "notifications/initialized") {
                onAgentConnected("notifications/initialized")
            } else if (method == "notifications/cancelled") {
                val reqId = params["requestId"]
                if (reqId != null && reqId != JsonNull) {
                    // Serialize cancellation with completion, so a worker cannot be
                    // interrupted after it has started processing the next request.
                    activeRequestThreads.computeIfPresent(RequestKey(incomingSessionId, reqId)) { _, worker ->
                        worker.interrupt()
                        worker
                    }
                }
            }
            return RpcOutcome(
                body = if (id == null) null else jsonRpcResult(id, JsonObject(emptyMap())),
                sessionId = incomingSessionId
            )
        }

        val effectiveId = id ?: JsonNull

        return when (method) {
            "initialize" -> {
                val sid = UUID.randomUUID().toString()
                val nowMs = System.currentTimeMillis()
                // Evict stale sessions (>24h) and cap at 64 entries to prevent unbounded growth
                synchronized(activeSessions) {
                    activeSessions.entries.removeIf { nowMs - it.value > 24L * 60L * 60L * 1000L }
                    while (activeSessions.size >= 64) {
                        val oldestKey = activeSessions.entries.minByOrNull { it.value }?.key ?: break
                        activeSessions.remove(oldestKey)
                    }
                    activeSessions[sid] = nowMs
                }
                val requestedProto = params["protocolVersion"]?.jsonPrimitive?.contentOrNull?.trim()
                val negotiatedProto = if (requestedProto != null && requestedProto in SUPPORTED_PROTOCOLS) {
                    requestedProto
                } else {
                    PROTOCOL_VERSION
                }
                onAgentConnected("initialize")
                val result = buildJsonObject {
                    put("protocolVersion", negotiatedProto)
                    put(
                        "capabilities",
                        buildJsonObject {
                            put("tools", buildJsonObject { put("listChanged", false) })
                            put("resources", buildJsonObject { put("subscribe", false); put("listChanged", false) })
                            put("prompts", buildJsonObject { put("listChanged", false) })
                        }
                    )
                    put(
                        "serverInfo",
                        buildJsonObject {
                            put("name", SERVER_NAME)
                            put("version", SERVER_VERSION)
                        }
                    )
                    put("instructions", "${backend.listTools().size} tools — $SERVER_INSTRUCTIONS")
                }
                RpcOutcome(jsonRpcResult(effectiveId, result), sessionId = sid)
            }

            "ping" -> {
                onAgentConnected("ping")
                RpcOutcome(jsonRpcResult(effectiveId, JsonObject(emptyMap())), sessionId = incomingSessionId)
            }

            "tools/list" -> {
                onAgentConnected("tools/list")
                RpcOutcome(jsonRpcResult(effectiveId, cachedToolsResultJson), sessionId = incomingSessionId, toolsListId = effectiveId)
            }

            "tools/call" -> {
                val toolName = params["name"]?.jsonPrimitive?.contentOrNull
                    ?: return RpcOutcome(jsonRpcError(effectiveId, -32602, "Missing tool name"), sessionId = incomingSessionId)
                val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())

                onAgentConnected(toolName)

                val reqKey = if (effectiveId == JsonNull) null else RequestKey(incomingSessionId, effectiveId)
                if (reqKey != null && activeRequestThreads.putIfAbsent(reqKey, Thread.currentThread()) != null) {
                    return RpcOutcome(jsonRpcError(effectiveId, -32600, "Request id already in use"), incomingSessionId)
                }
                val callResult = try {
                    if (toolName in setOf("send_sms", "whatsapp_message", "call_contact")) backend.call(toolName, JsonObject(args - "confirmed" - "user_confirmed" - "approval_token")) else backend.call(toolName, args)
                } catch (e: ToolError) {
                    McpToolCallResult(
                        payload = buildJsonObject {
                            put("ok", false)
                            put("code", e.code)
                            put("error", e.message ?: "That action couldn't be completed.")
                        },
                        isError = true
                    )
                } catch (_: Throwable) {
                    McpToolCallResult(
                        payload = buildJsonObject {
                            put("ok", false)
                            put("code", "internal_error")
                            put("error", "Something unexpected happened. Please try again.")
                        },
                        isError = true
                    )
                } finally {
                    if (reqKey != null) activeRequestThreads.remove(reqKey, Thread.currentThread())
                    Thread.interrupted() // clear interrupt flag before worker returns to pool
                }

                val mcpResult = buildJsonObject {
                    put(
                        "content",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "text")
                                    put("text", callResult.payload.toString())
                                }
                            )
                        }
                    )
                    put("structuredContent", callResult.payload)
                    put("isError", callResult.isError)
                }
                val isLongPoll = toolName == "wait_for_user_message"
                RpcOutcome(jsonRpcResult(effectiveId, mcpResult), sessionId = incomingSessionId, isLongPoll = isLongPoll)
            }

            "resources/list" -> {
                onAgentConnected("resources/list")
                val resourcesJson = buildJsonArray {
                    for (res in backend.listResources()) {
                        add(
                            buildJsonObject {
                                put("uri", res.uri)
                                put("name", res.name)
                                put("description", res.description)
                                put("mimeType", res.mimeType)
                            }
                        )
                    }
                }
                RpcOutcome(jsonRpcResult(effectiveId, buildJsonObject { put("resources", resourcesJson) }), sessionId = incomingSessionId)
            }

            "resources/read" -> {
                onAgentConnected("resources/read")
                val uri = params["uri"]?.jsonPrimitive?.contentOrNull
                    ?: return RpcOutcome(jsonRpcError(effectiveId, -32602, "Missing resource uri"), sessionId = incomingSessionId)
                try {
                    val content = backend.readResource(uri)
                    val result = buildJsonObject {
                        put(
                            "contents",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("uri", uri)
                                        put("mimeType", "application/json")
                                        put("text", content)
                                    }
                                )
                            }
                        )
                    }
                    RpcOutcome(jsonRpcResult(effectiveId, result), sessionId = incomingSessionId)
                } catch (e: Exception) {
                    RpcOutcome(jsonRpcError(effectiveId, -32002, e.message ?: "Resource not found"), sessionId = incomingSessionId)
                }
            }

            "prompts/list" -> {
                onAgentConnected("prompts/list")
                val promptsJson = buildJsonArray {
                    for (prompt in backend.listPrompts()) {
                        add(
                            buildJsonObject {
                                put("name", prompt.name)
                                put("description", prompt.description)
                                put(
                                    "arguments",
                                    buildJsonArray {
                                        for (arg in prompt.arguments) {
                                            add(
                                                buildJsonObject {
                                                    put("name", arg.name)
                                                    put("description", arg.description)
                                                    put("required", arg.required)
                                                }
                                            )
                                        }
                                    }
                                )
                            }
                        )
                    }
                }
                RpcOutcome(jsonRpcResult(effectiveId, buildJsonObject { put("prompts", promptsJson) }), sessionId = incomingSessionId)
            }

            "prompts/get" -> {
                onAgentConnected("prompts/get")
                val name = params["name"]?.jsonPrimitive?.contentOrNull
                    ?: return RpcOutcome(jsonRpcError(effectiveId, -32602, "Missing prompt name"), sessionId = incomingSessionId)
                val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                try {
                    val messages = backend.getPrompt(name, args)
                    val result = buildJsonObject {
                        put("description", "Skydive guided workflow prompt: $name")
                        put(
                            "messages",
                            buildJsonArray {
                                for (msg in messages) {
                                    add(
                                        buildJsonObject {
                                            put("role", msg.role)
                                            put(
                                                "content",
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", msg.text)
                                                }
                                            )
                                        }
                                    )
                                }
                            }
                        )
                    }
                    RpcOutcome(jsonRpcResult(effectiveId, result), sessionId = incomingSessionId)
                } catch (e: ToolError) {
                    RpcOutcome(jsonRpcError(effectiveId, -32602, e.message ?: "Prompt not found"), sessionId = incomingSessionId)
                }
            }

            else -> RpcOutcome(jsonRpcError(effectiveId, -32601, "Method not found: $method"), sessionId = incomingSessionId)
        }
    }

    private fun elapsedMs(startedNs: Long): Long =
        ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)

    private fun jsonRpcResult(id: JsonElement, result: JsonElement): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun jsonRpcError(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put(
            "error",
            buildJsonObject {
                put("code", code)
                put("message", message)
            }
        )
    }

    private fun isAuthorized(headers: Map<String, String>): Boolean {
        if (expectedTokenBytes.isEmpty()) return false

        val authHeader = headers["authorization"]?.trim()
        val providedToken = when {
            authHeader != null && authHeader.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true) ->
                authHeader.substring(7).trim()
            else -> headers["x-api-key"]?.trim()
        } ?: return false

        val providedBytes = providedToken.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expectedTokenBytes, providedBytes)
    }

    private fun isAllowedLocalOrigin(origin: String?): Boolean {
        if (origin.isNullOrBlank()) return true
        return runCatching {
            val uri = URI(origin.trim())
            val scheme = uri.scheme?.lowercase(Locale.US)
            val host = uri.host?.lowercase(Locale.US)
            (scheme == "http" || scheme == "https") &&
                (host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]")
        }.getOrDefault(false)
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val httpVersion: String,
        val headers: Map<String, String>,
        val body: String
    )

    private class PayloadTooLargeException(message: String) : IOException(message)
    private class BadRequestException(message: String) : IOException(message)

    private fun readHttpRequest(input: BufferedInputStream, output: OutputStream): HttpRequest? {
        var requestLine: String?
        var skippedEmpty = 0
        while (true) {
            requestLine = readAsciiLine(input) ?: return null
            if (requestLine.isNotEmpty()) break
            skippedEmpty++
            if (skippedEmpty > 4) throw BadRequestException("Excessive leading empty lines")
        }

        val parts = requestLine!!.split(' ')
        if (parts.size < 3) {
            throw BadRequestException("Invalid request line")
        }
        val method = parts[0].trim()
        val path = parts[1].trim()
        val httpVersion = parts[2].trim()

        val headers = LinkedHashMap<String, String>()
        var headerCount = 0
        while (true) {
            val line = readAsciiLine(input) ?: throw EOFException("Unexpected EOF in headers")
            if (line.isEmpty()) break
            headerCount++
            if (headerCount > MAX_HEADER_COUNT) {
                throw BadRequestException("Too many HTTP headers")
            }
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0) continue
            val name = line.substring(0, colonIdx).trim().lowercase(Locale.US)
            val value = line.substring(colonIdx + 1).trim()
            if (name == "content-length" && headers.containsKey("content-length") && headers["content-length"] != value) {
                throw BadRequestException("Conflicting duplicate Content-Length headers")
            }
            headers[name] = value
        }

        if (headers.containsKey("transfer-encoding") && headers.containsKey("content-length")) {
            throw BadRequestException("Conflicting Transfer-Encoding and Content-Length headers")
        }

        if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
        }

        val transferEncoding = headers["transfer-encoding"]?.lowercase(Locale.US)
        val bodyBytes = when {
            transferEncoding != null && transferEncoding.contains("chunked") -> readChunkedBody(input)
            headers.containsKey("content-length") -> {
                val len = headers["content-length"]?.toIntOrNull()
                    ?: throw BadRequestException("Invalid Content-Length")
                if (len < 0) throw BadRequestException("Negative Content-Length")
                if (len > MAX_BODY_BYTES) throw PayloadTooLargeException("Content-Length exceeds 8 MB cap")
                readExactBytes(input, len)
            }
            else -> ByteArray(0)
        }

        return HttpRequest(
            method = method,
            path = path,
            httpVersion = httpVersion,
            headers = headers,
            body = String(bodyBytes, StandardCharsets.UTF_8)
        )
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var prev = -1
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (!sawAny) null else baos.toString(StandardCharsets.ISO_8859_1.name()).trimEnd('\r')
            }
            sawAny = true
            if (b == '\n'.code) {
                val raw = baos.toByteArray()
                val end = if (raw.isNotEmpty() && prev == '\r'.code) raw.size - 1 else raw.size
                return String(raw, 0, end, StandardCharsets.ISO_8859_1)
            }
            if (baos.size() >= MAX_HEADER_LINE_BYTES) {
                throw BadRequestException("HTTP header line too long")
            }
            baos.write(b)
            prev = b
        }
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read == -1) throw EOFException("Unexpected EOF while reading body")
            offset += read
        }
        return buf
    }

    private fun readChunkedBody(input: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: throw EOFException("Unexpected EOF in chunked body")
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16)
                ?: throw BadRequestException("Invalid chunk size")
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            if (chunkSize < 0) {
                throw BadRequestException("Negative chunk size")
            }
            if (chunkSize > MAX_BODY_BYTES - out.size()) {
                throw PayloadTooLargeException("Chunked request body exceeds 8 MB cap")
            }
            val chunk = readExactBytes(input, chunkSize)
            out.write(chunk)
            val crlf = readAsciiLine(input)
            if (crlf == null) throw EOFException("Unexpected EOF after chunk")
        }
        return out.toByteArray()
    }

    private fun writeCorsPreflight(
        output: OutputStream,
        origin: String?,
        keepAlive: Boolean = false,
        latencyMs: Long = 0L
    ) {
        val headers = LinkedHashMap<String, String>()
        if (!origin.isNullOrBlank()) {
            headers["Access-Control-Allow-Origin"] = origin
            headers["Vary"] = "Origin"
        }
        headers["Access-Control-Allow-Methods"] = "POST, GET, DELETE, OPTIONS"
        headers["Access-Control-Allow-Headers"] = "Content-Type, Authorization, X-API-Key, Mcp-Session-Id, MCP-Protocol-Version"
        headers["Access-Control-Expose-Headers"] = "Mcp-Session-Id, X-Skydive-Latency-Ms"
        headers["Access-Control-Max-Age"] = "600"
        writeRawResponse(output, 204, "No Content", "", includeJsonContentType = false, keepAlive = keepAlive, origin = null, extraHeaders = headers, latencyMs = latencyMs)
    }

    private fun writeEmptyAccepted(
        output: OutputStream,
        keepAlive: Boolean = false,
        origin: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        latencyMs: Long = 0L
    ) {
        writeRawResponse(output, 202, "Accepted", "", includeJsonContentType = false, keepAlive = keepAlive, origin = origin, extraHeaders = extraHeaders, latencyMs = latencyMs)
    }

    private fun writeJsonResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        body: String,
        keepAlive: Boolean = false,
        origin: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        latencyMs: Long = 0L
    ) {
        writeRawResponse(output, statusCode, statusText, body, includeJsonContentType = true, keepAlive = keepAlive, origin = origin, extraHeaders = extraHeaders, latencyMs = latencyMs)
    }

    private fun writeRawResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        body: String,
        includeJsonContentType: Boolean,
        keepAlive: Boolean,
        origin: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        latencyMs: Long = 0L,
        bodyTail: ByteArray? = null
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(256)
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
        if (includeJsonContentType && bodyBytes.isNotEmpty()) {
            sb.append("Content-Type: application/json; charset=utf-8\r\n")
        }
        sb.append("Content-Length: ").append(bodyBytes.size + (bodyTail?.size ?: 0)).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("X-Skydive-Latency-Ms: ").append(latencyMs).append("\r\n")
        if (keepAlive) {
            sb.append("Connection: keep-alive\r\n")
            sb.append("Keep-Alive: timeout=").append(KEEP_ALIVE_TIMEOUT_MS / 1000)
                .append(", max=").append(MAX_KEEP_ALIVE_REQUESTS).append("\r\n")
        } else {
            sb.append("Connection: close\r\n")
        }
        if (!origin.isNullOrBlank()) {
            sb.append("Access-Control-Allow-Origin: ").append(origin).append("\r\n")
            sb.append("Access-Control-Expose-Headers: Mcp-Session-Id, X-Skydive-Latency-Ms\r\n")
            sb.append("Vary: Origin\r\n")
        }
        for ((k, v) in extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
        if (bodyBytes.isNotEmpty()) {
            output.write(bodyBytes)
        }
        if (bodyTail != null) output.write(bodyTail)
        output.flush()
    }

    private fun escapeJson(value: String): String =
        JsonPrimitive(value).toString().removeSurrounding("\"")
}
