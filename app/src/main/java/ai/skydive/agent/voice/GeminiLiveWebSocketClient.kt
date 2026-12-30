package ai.skydive.agent.voice

import android.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Lightweight, zero-dependency RFC 6455 TLS WebSocket transport for Android & JVM.
 *
 * Powers BOTH:
 *   1) Cartesia Sonic 3.6 Persistent Streaming WebSocket (`wss://api.cartesia.ai/tts/websocket`)
 *      with `context_id` continuations (`continue: true/false`) and instant `<10ms` server-side
 *      barge-in cancellation (`{"context_id": "...", "cancel": true}`).
 *   2) Google AI Studio Gemini Live API (`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`)
 *      for persistent low-latency bidirectional text/audio streaming without per-turn REST handshakes.
 */
internal class LightweightTlsWebSocket(
    private val uri: URI,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val connectTimeoutMs: Int = 4_500,
    private val readTimeoutMs: Int = 30_000,
    private val onTextFrame: (String) -> Unit,
    private val onBinaryFrame: (ByteArray) -> Unit = {},
    private val onClosed: (String) -> Unit = {}
) {
    @Volatile var handshakeStatus: Int? = null
        private set
    private val open = AtomicBoolean(false)
    private val writeLock = Any()
    private val rng = SecureRandom()
    private var socket: SSLSocket? = null
    private var input: BufferedInputStream? = null
    private var output: BufferedOutputStream? = null
    private var readerThread: Thread? = null

    fun isOpen(): Boolean = open.get() && socket?.isClosed == false && socket?.isConnected == true

    fun connect(): Boolean {
        return try {
            if (!uri.scheme.equals("wss", ignoreCase = true)) return false
            val host = uri.host ?: return false
            val port = if (uri.port > 0) uri.port else 443
            val rawPath = buildString {
                append(uri.rawPath?.ifEmpty { "/" } ?: "/")
                if (!uri.rawQuery.isNullOrEmpty()) {
                    append('?').append(uri.rawQuery)
                }
            }

            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val tcp = java.net.Socket()
            val ssl = try {
                tcp.tcpNoDelay = true
                tcp.keepAlive = true
                tcp.connect(InetSocketAddress(host, port), connectTimeoutMs)
                factory.createSocket(tcp, host, port, true) as SSLSocket
            } catch (failure: Exception) {
                runCatching { tcp.close() }
                throw failure
            }
            socket = ssl
            ssl.soTimeout = connectTimeoutMs
            ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            ssl.startHandshake()

            val keyBytes = ByteArray(16).also { rng.nextBytes(it) }
            val wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
            val expectedAccept = Base64.encodeToString(
                MessageDigest.getInstance("SHA-1")
                    .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.ISO_8859_1)),
                Base64.NO_WRAP
            )

            val req = buildString {
                append("GET $rawPath HTTP/1.1\r\n")
                append("Host: $host\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: $wsKey\r\n")
                append("Sec-WebSocket-Version: 13\r\n")
                for ((k, v) in extraHeaders) {
                    val safeK = k.replace("\r", "").replace("\n", "")
                    val safeV = v.replace("\r", "").replace("\n", "")
                    append("$safeK: $safeV\r\n")
                }
                append("\r\n")
            }

            val ins = BufferedInputStream(ssl.inputStream, 32 * 1024)
            val outs = BufferedOutputStream(ssl.outputStream, 16 * 1024)
            outs.write(req.toByteArray(StandardCharsets.ISO_8859_1))
            outs.flush()

            val statusLine = readHttpLine(ins) ?: throw IOException("Empty WebSocket handshake response")
            handshakeStatus = statusLine.split(" ").getOrNull(1)?.toIntOrNull()
            if (handshakeStatus != 101) {
                ssl.close()
                return false
            }
            var acceptHeader = ""
            var headerLines = 0
            while (headerLines < 64) {
                val h = readHttpLine(ins) ?: break
                if (h.isEmpty()) break
                headerLines++
                if (h.startsWith("Sec-WebSocket-Accept:", ignoreCase = true)) {
                    acceptHeader = h.substringAfter(':').trim()
                }
            }
            if (acceptHeader != expectedAccept) {
                ssl.close()
                return false
            }

            ssl.soTimeout = readTimeoutMs
            input = ins
            output = outs
            open.set(true)

            readerThread = Thread({
                readLoop(ins)
            }, "JarvisTlsWs-${host.take(16)}").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Throwable) {
            close()
            false
        }
    }

    fun sendText(text: String): Boolean {
        if (!isOpen()) return false
        val payload = text.toByteArray(StandardCharsets.UTF_8)
        return sendFrame(opcode = 0x1, payload = payload)
    }

    fun sendPing(): Boolean = sendFrame(opcode = 0x9, payload = ByteArray(0))

    private fun sendFrame(opcode: Int, payload: ByteArray): Boolean {
        val outs = output ?: return false
        val len = payload.size
        // Generate CSPRNG mask & XOR payload BEFORE taking writeLock to minimize TLS contention
        val mask = ByteArray(4).also { rng.nextBytes(it) }
        val masked = if (len > 0) {
            ByteArray(len).also { dst ->
                for (i in 0 until len) {
                    dst[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                }
            }
        } else ByteArray(0)

        return try {
            synchronized(writeLock) {
                val b0 = 0x80 or (opcode and 0x0F)
                outs.write(b0)
                when {
                    len <= 125 -> outs.write(0x80 or len)
                    len <= 65535 -> {
                        outs.write(0x80 or 126)
                        outs.write((len ushr 8) and 0xFF)
                        outs.write(len and 0xFF)
                    }
                    else -> {
                        outs.write(0x80 or 127)
                        val l = len.toLong()
                        for (shift in 56 downTo 0 step 8) {
                            outs.write(((l ushr shift) and 0xFFL).toInt())
                        }
                    }
                }
                outs.write(mask)
                if (len > 0) outs.write(masked)
                outs.flush()
            }
            true
        } catch (_: Throwable) {
            close()
            false
        }
    }

    private fun readLoop(ins: BufferedInputStream) {
        var fragOpcode = 0
        val fragBuffer = ByteArrayOutputStream()
        var closeReason = "closed"
        try {
            while (open.get()) {
                val b0 = ins.read()
                if (b0 < 0) break
                val b1 = ins.read()
                if (b1 < 0) break

                val fin = (b0 and 0x80) != 0
                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    val hi = ins.read()
                    val lo = ins.read()
                    if (hi < 0 || lo < 0) break
                    len = ((hi shl 8) or lo).toLong()
                } else if (len == 127L) {
                    len = 0L
                    for (i in 0 until 8) {
                        val v = ins.read()
                        if (v < 0) throw EOFException()
                        len = (len shl 8) or v.toLong()
                    }
                }
                if (len < 0L || len > 16L * 1024L * 1024L) break
                val maskKey = if (masked) ByteArray(4).also { readExact(ins, it, 4) } else null
                val data = ByteArray(len.toInt())
                if (data.isNotEmpty()) {
                    readExact(ins, data, data.size)
                    if (maskKey != null) {
                        for (i in data.indices) {
                            data[i] = (data[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                        }
                    }
                }

                when (opcode) {
                    0x8 -> {
                        closeReason = if (data.size >= 2) {
                            val code = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                            val msg = if (data.size > 2) String(data, 2, data.size - 2, StandardCharsets.UTF_8) else ""
                            if (msg.isNotBlank()) "ws_$code:$msg" else "ws_$code"
                        } else {
                            "ws_close"
                        }
                        break
                    }
                    0x9 -> sendFrame(opcode = 0xA, payload = data) // Ping -> Pong
                    0xA -> Unit // Pong
                    0x1, 0x2 -> {
                        if (fin) {
                            if (opcode == 0x1) onTextFrame(String(data, StandardCharsets.UTF_8))
                            else onBinaryFrame(data)
                        } else {
                            fragOpcode = opcode
                            fragBuffer.reset()
                            fragBuffer.write(data)
                        }
                    }
                    0x0 -> {
                        if (fragBuffer.size() + data.size > 16 * 1024 * 1024) break
                        fragBuffer.write(data)
                        if (fin) {
                            val full = fragBuffer.toByteArray()
                            fragBuffer.reset()
                            if (fragOpcode == 0x1) onTextFrame(String(full, StandardCharsets.UTF_8))
                            else if (fragOpcode == 0x2) onBinaryFrame(full)
                        }
                    }
                }
            }
        } catch (_: java.net.SocketTimeoutException) {
            closeReason = "heartbeat_timeout"
        } catch (_: Throwable) {
            // Connection closed
        } finally {
            val wasOpen = open.getAndSet(false)
            runCatching { socket?.close() }
            if (wasOpen) onClosed(closeReason)
        }
    }

    private fun readExact(ins: BufferedInputStream, dst: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val r = ins.read(dst, off, len - off)
            if (r < 0) throw EOFException()
            off += r
        }
    }

    private fun readHttpLine(ins: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (out.size() < 8192) {
            val b = ins.read()
            if (b < 0) return if (out.size() == 0) null else out.toString(StandardCharsets.ISO_8859_1.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString(StandardCharsets.ISO_8859_1.name())
    }

    fun close() {
        val wasOpen = open.getAndSet(false)
        if (wasOpen) {
            runCatching { sendFrame(opcode = 0x8, payload = ByteArray(0)) }
        }
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    /**
     * Immediate 0 ms socket drop (skips RFC 6455 close-frame handshake so Cut -> Restart never hangs).
     */
    fun abortNow() {
        open.set(false)
        val s = socket
        socket = null
        input = null
        output = null
        if (s != null) {
            runCatching { s.close() }
        }
    }
}

/**
 * Persistent Cartesia Sonic 3.6 WebSocket Streamer (`wss://api.cartesia.ai/tts/websocket`).
 *
 * Eliminates repeated per-sentence TCP/TLS handshakes, streams PCM chunks in real time,
 * supports `context_id` prosody continuations (`continue: true/false`), and sends
 * `{"context_id": "...", "cancel": true}` immediately on barge-in.
 */
object CartesiaWebSocketPool {

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    internal class ContextStream {
        val queue = LinkedBlockingQueue<ByteArray>()
        val done = AtomicBoolean(false)
        @Volatile var error: String? = null
    }

    /**
     * Single-context Cartesia Sonic 3.6 WebSocket continuation stream.
     * Reuses ONE `context_id` across all streamed clauses in an AI reply (`continue: true`
     * with managed `max_buffer_delay_ms`, ending with empty transcript + `continue: false`)
     * so intonation, rhythm, and pitch stay seamlessly continuous.
     */
    class TurnSession internal constructor(
        val contextId: String,
        private val socket: LightweightTlsWebSocket,
        private val voiceId: String,
        private val modelId: String,
        private val language: String,
        private val normalization: String?,
        private val sampleRate: Int,
        private val speed: Float,
        private val volume: Float,
        private val stream: ContextStream
    ) {
        private val finishedSending = AtomicBoolean(false)

        fun pushChunk(transcriptChunk: String, maxBufferDelayMs: Int = 160): Boolean {
            if (finishedSending.get() || transcriptChunk.isBlank()) return false
            val frame = buildWsRequestJson(
                contextId = contextId,
                transcript = transcriptChunk,
                voiceId = voiceId,
                modelId = modelId,
                language = language,
                sampleRate = sampleRate,
                speed = speed,
                volume = volume,
                continueContext = true,
                maxBufferDelayMs = maxBufferDelayMs,
                normalization = normalization
            )
            return socket.sendText(frame)
        }

        fun finishInputs(): Boolean {
            if (!finishedSending.compareAndSet(false, true)) return true
            val frame = buildWsRequestJson(
                contextId = contextId,
                transcript = "",
                voiceId = voiceId,
                modelId = modelId,
                language = language,
                sampleRate = sampleRate,
                speed = speed,
                volume = volume,
                continueContext = false,
                maxBufferDelayMs = 0,
                normalization = normalization
            )
            return socket.sendText(frame)
        }

        fun drainAudio(
            cancelled: AtomicBoolean,
            onPcmChunk: (ByteArray) -> Unit,
            onError: (String) -> Unit
        ): Boolean {
            var receivedAudio = false
            var waitedIdleMs = 0L
            return try {
                while (!cancelled.get()) {
                    val chunk = stream.queue.poll(70L, TimeUnit.MILLISECONDS)
                    if (chunk == null) {
                        if (stream.done.get()) break
                        waitedIdleMs += 70L
                        val timeoutLimit = if (finishedSending.get() || !receivedAudio) 2_200L else 6_000L
                        if (waitedIdleMs >= timeoutLimit) {
                            if (!receivedAudio) {
                                // Dead mobile NAT socket: drop so next turn/HTTP fallback recovers cleanly
                                runCatching { socket.abortNow() }
                                synchronized(lock) { if (ws === socket) ws = null }
                            }
                            break
                        }
                        continue
                    }
                    waitedIdleMs = 0L
                    if (chunk === EOF_MARKER || chunk.isEmpty()) break
                    receivedAudio = true
                    if (!cancelled.get()) onPcmChunk(chunk)
                }
                if (cancelled.get()) cancelContext(contextId)
                stream.error?.let { err ->
                    if (!receivedAudio && !cancelled.get()) onError(err)
                }
                receivedAudio
            } finally {
                activeContexts.remove(contextId)
            }
        }
    }

    private val activeContexts = ConcurrentHashMap<String, ContextStream>()
    @Volatile private var ws: LightweightTlsWebSocket? = null
    @Volatile private var boundApiKey: String = ""
    @Volatile private var lastUsedAtMs: Long = 0L
    private val EOF_MARKER = ByteArray(0)

    internal fun buildWsRequestJson(
        contextId: String,
        transcript: String,
        voiceId: String,
        modelId: String,
        language: String,
        sampleRate: Int,
        speed: Float,
        volume: Float,
        continueContext: Boolean,
        maxBufferDelayMs: Int? = null,
        normalization: String? = null
    ): String {
        val clampedSpeed = kotlin.math.round(speed.coerceIn(CartesiaTtsClient.SPEED_MIN, CartesiaTtsClient.SPEED_MAX) * 100f) / 100f
        val clampedVolume = kotlin.math.round(volume.coerceIn(CartesiaTtsClient.VOLUME_MIN, CartesiaTtsClient.VOLUME_MAX) * 100f) / 100f
        val safeModel = modelId.trim().let {
            if (it.isEmpty() || it.equals("sonic-3", ignoreCase = true)) CartesiaTtsClient.DEFAULT_MODEL_ID else it
        }
        return buildJsonObject {
            put("context_id", contextId)
            put("model_id", safeModel)
            put("transcript", transcript)
            // Cartesia-Version 2026-08-14 requires plain UUID string for "voice"
            put("voice", voiceId.trim())
            put("output_format", buildJsonObject {
                put("container", "raw")
                put("encoding", "pcm_s16le")
                put("sample_rate", sampleRate)
            })
            if (language.isNotBlank()) put("language", language.trim())
            if (!normalization.isNullOrBlank()) put("normalization", normalization.trim())
            put("continue", continueContext)
            if (maxBufferDelayMs != null && maxBufferDelayMs >= 0) {
                put("max_buffer_delay_ms", maxBufferDelayMs)
            }
            put("generation_config", buildJsonObject {
                put("speed", clampedSpeed.toDouble())
                put("volume", clampedVolume.toDouble())
            })
        }.toString()
    }

    internal fun buildCancelJson(contextId: String): String = buildJsonObject {
        put("context_id", contextId)
        put("cancel", true)
    }.toString()

    private fun ensureConnected(apiKey: String): LightweightTlsWebSocket? {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) return null
        synchronized(lock) {
            val current = ws
            val idleTooLong = System.currentTimeMillis() - lastUsedAtMs > 25_000L
            if (current != null && current.isOpen() && boundApiKey == cleanKey && !idleTooLong) {
                lastUsedAtMs = System.currentTimeMillis()
                return current
            }
            current?.abortNow()
            ws = null

            val uri = URI("wss://api.cartesia.ai/tts/websocket?cartesia_version=${CartesiaTtsClient.API_VERSION}")
            val client = LightweightTlsWebSocket(
                uri = uri,
                extraHeaders = mapOf(
                    "X-API-Key" to cleanKey,
                    "Cartesia-Version" to CartesiaTtsClient.API_VERSION
                ),
                connectTimeoutMs = 3_000,
                readTimeoutMs = 45_000,
                onTextFrame = { frame -> handleIncomingFrame(frame) },
                onClosed = {
                    for ((_, ctx) in activeContexts) {
                        ctx.done.set(true)
                        ctx.queue.offer(EOF_MARKER)
                    }
                    activeContexts.clear()
                }
            )
            return if (client.connect()) {
                ws = client
                boundApiKey = cleanKey
                lastUsedAtMs = System.currentTimeMillis()
                client
            } else null
        }
    }

    fun openTurnSession(
        apiKey: String,
        voiceId: String,
        language: String,
        modelId: String = CartesiaTtsClient.DEFAULT_MODEL_ID,
        sampleRate: Int = CartesiaTtsClient.DEFAULT_SAMPLE_RATE,
        speed: Float = CartesiaTtsClient.DEFAULT_SPEED,
        volume: Float = CartesiaTtsClient.DEFAULT_VOLUME
    ): TurnSession? {
        val socket = ensureConnected(apiKey) ?: return null
        val ctxId = "jarvis_${UUID.randomUUID()}"
        val stream = ContextStream()
        activeContexts[ctxId] = stream
        val norm = if (language.equals("hi", ignoreCase = true)) "en-IN" else null
        return TurnSession(
            contextId = ctxId,
            socket = socket,
            voiceId = voiceId,
            modelId = modelId,
            language = language,
            normalization = norm,
            sampleRate = sampleRate,
            speed = speed,
            volume = volume,
            stream = stream
        )
    }

    private fun handleIncomingFrame(rawFrame: String) {
        lastUsedAtMs = System.currentTimeMillis()
        val obj = runCatching { json.parseToJsonElement(rawFrame).jsonObject }.getOrNull() ?: return
        val ctxId = obj["context_id"]?.jsonPrimitive?.contentOrNull ?: return
        val stream = activeContexts[ctxId] ?: return
        val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val isDone = obj["done"]?.jsonPrimitive?.booleanOrNull == true || type == "done"

        if (type == "error" || obj.containsKey("error")) {
            stream.error = obj["message"]?.jsonPrimitive?.contentOrNull
                ?: obj["error"]?.jsonPrimitive?.contentOrNull
                ?: "Cartesia WebSocket error"
            stream.done.set(true)
            stream.queue.offer(EOF_MARKER)
            return
        }
        val b64 = obj["data"]?.jsonPrimitive?.contentOrNull
        if (!b64.isNullOrEmpty()) {
            val pcm = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
            if (pcm != null && pcm.isNotEmpty()) stream.queue.offer(pcm)
        }
        if (isDone) {
            stream.done.set(true)
            stream.queue.offer(EOF_MARKER)
        }
    }

    fun cancelContext(contextId: String) {
        val stream = activeContexts.remove(contextId)
        stream?.done?.set(true)
        stream?.queue?.offer(EOF_MARKER)
        ws?.takeIf { it.isOpen() }?.sendText(buildCancelJson(contextId))
    }

    fun cancelAllActiveContexts() {
        for (id in activeContexts.keys.toList()) cancelContext(id)
    }

    fun streamUtterancePcm(
        text: String,
        apiKey: String,
        voiceId: String,
        language: String,
        modelId: String,
        sampleRate: Int,
        speed: Float,
        volume: Float,
        cancelled: AtomicBoolean,
        onPcmChunk: (ByteArray) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (cancelled.get()) return false
        val turn = openTurnSession(apiKey, voiceId, language, modelId, sampleRate, speed, volume) ?: return false
        if (!turn.pushChunk(text, maxBufferDelayMs = 0)) {
            cancelContext(turn.contextId)
            return false
        }
        turn.finishInputs()
        return turn.drainAudio(cancelled, onPcmChunk, onError)
    }

    fun prewarm(apiKey: String) {
        if (apiKey.isBlank()) return
        Thread({ runCatching { ensureConnected(apiKey) } }, "CartesiaWsPrewarm").apply {
            isDaemon = true
            start()
        }
    }

    fun closeAll() {
        synchronized(lock) {
            for (id in activeContexts.keys.toList()) {
                runCatching { ws?.sendText(buildCancelJson(id)) }
            }
            activeContexts.clear()
            ws?.abortNow()
            ws = null
            boundApiKey = ""
        }
    }
}

/**
 * Persistent Google AI Studio Gemini Live API (`BidiGenerateContent`) WebSocket Client.
 *
 * Evaluation & Architectural Role:
 * - Connects to `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`
 *   using `x-goog-api-key` handshake header and `responseModalities: ["TEXT"]` when paired with Cartesia Sonic 3.6,
 *   avoiding slow sequential REST TLS handshakes while ensuring zero duplicate audio generation.
 * - Supports mid-turn barge-in interruption (`abortActiveTurn()`) and automatic fallback to HTTP/1.1 Keep-Alive SSE
 *   (`streamGenerateContent?alt=sse`) whenever a model ID does not support `BidiGenerateContent`.
 */
object GeminiLiveWebSocketClient {

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    @Volatile private var ws: LightweightTlsWebSocket? = null
    @Volatile private var activeKey: String = ""
    @Volatile private var activeModel: String = ""
    @Volatile private var activeSystemHash: Int = 0
    @Volatile private var setupLatch: CountDownLatch? = null
    @Volatile private var currentDeltaCallback: ((String) -> Unit)? = null
    @Volatile private var currentTurnLatch: CountDownLatch? = null

    private val unsupportedModels = ConcurrentHashMap.newKeySet<String>()

    fun supportsLiveWebSocket(model: String): Boolean {
        val m = model.trim().lowercase()
        if (m.isEmpty() || m in unsupportedModels) return false
        return m.contains("live") || m.contains("flash-exp") || m.contains("native-audio")
    }

    internal fun buildSetupPayload(model: String, systemPrompt: String): String {
        val fullModel = if (model.startsWith("models/")) model else "models/$model"
        return buildJsonObject {
            put("setup", buildJsonObject {
                put("model", fullModel)
                // Omit thinkingConfig here per Live API spec (unsupported models reject thinkingConfig with WS 1007)
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("TEXT")) })
                    put("temperature", 0.78)
                })
                if (systemPrompt.isNotBlank()) {
                    put("systemInstruction", buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", systemPrompt) })
                        })
                    })
                }
            })
        }.toString()
    }

    internal fun buildClientTurnPayload(
        userText: String,
        priorHistory: List<Pair<String, String>> = emptyList()
    ): String =
        buildJsonObject {
            put("clientContent", buildJsonObject {
                put("turns", buildJsonArray {
                    for ((role, content) in priorHistory.takeLast(8)) {
                        add(buildJsonObject {
                            put("role", if (role == "assistant") "model" else "user")
                            put("parts", buildJsonArray {
                                add(buildJsonObject { put("text", content) })
                            })
                        })
                    }
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", userText) })
                        })
                    })
                })
                put("turnComplete", true)
            })
        }.toString()

    fun abortActiveTurn() {
        currentDeltaCallback = null
        currentTurnLatch?.countDown()
    }

    fun streamTextTurn(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        priorHistory: List<Pair<String, String>> = emptyList(),
        onDelta: (String) -> Unit
    ): Boolean {
        val cleanKey = apiKey.trim()
        if (!supportsLiveWebSocket(model) || cleanKey.isBlank()) return false
        val sysHash = systemPrompt.hashCode()
        var freshlyOpened = false
        val socket = synchronized(lock) {
            val cur = ws
            if (cur != null && cur.isOpen() && activeKey == cleanKey && activeModel == model && activeSystemHash == sysHash) {
                cur
            } else {
                cur?.close()
                ws = null
                val latch = CountDownLatch(1)
                setupLatch = latch
                val encodedKey = java.net.URLEncoder.encode(cleanKey, StandardCharsets.UTF_8.name())
                val uri = URI(
                    "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$encodedKey"
                )
                val client = LightweightTlsWebSocket(
                    uri = uri,
                    extraHeaders = mapOf("x-goog-api-key" to cleanKey),
                    connectTimeoutMs = 3_000,
                    readTimeoutMs = 45_000,
                    onTextFrame = { frame -> onServerFrame(frame) },
                    onClosed = {
                        setupLatch?.countDown()
                        currentTurnLatch?.countDown()
                    }
                )
                if (!client.connect() || !client.sendText(buildSetupPayload(model, systemPrompt))) {
                    unsupportedModels.add(model.lowercase())
                    return false
                }
                if (!latch.await(2_500L, TimeUnit.MILLISECONDS) || !client.isOpen()) {
                    client.close()
                    unsupportedModels.add(model.lowercase())
                    return false
                }
                ws = client
                activeKey = cleanKey
                activeModel = model
                activeSystemHash = sysHash
                freshlyOpened = true
                client
            }
        }

        val turnLatch = CountDownLatch(1)
        var emitted = false
        currentTurnLatch = turnLatch
        currentDeltaCallback = { chunk ->
            emitted = true
            onDelta(chunk)
        }
        return try {
            val seedHistory = if (freshlyOpened) priorHistory else emptyList()
            if (!socket.sendText(buildClientTurnPayload(userPrompt, seedHistory))) return false
            turnLatch.await(15_000L, TimeUnit.MILLISECONDS)
            emitted
        } finally {
            currentDeltaCallback = null
            currentTurnLatch = null
        }
    }

    private fun onServerFrame(rawFrame: String) {
        val obj = runCatching { json.parseToJsonElement(rawFrame).jsonObject }.getOrNull() ?: return
        if (obj.containsKey("setupComplete")) {
            setupLatch?.countDown()
            return
        }
        val serverContent = obj["serverContent"]?.jsonObject ?: return
        val parts: JsonArray? = serverContent["modelTurn"]?.jsonObject?.get("parts")?.jsonArray
        if (parts != null) {
            for (el in parts) {
                val txt = el.jsonObject["text"]?.jsonPrimitive?.contentOrNull
                if (!txt.isNullOrEmpty()) {
                    currentDeltaCallback?.invoke(txt)
                }
            }
        }
        if (serverContent["turnComplete"]?.jsonPrimitive?.booleanOrNull == true ||
            serverContent["interrupted"]?.jsonPrimitive?.booleanOrNull == true
        ) {
            currentTurnLatch?.countDown()
        }
    }

    fun close() {
        synchronized(lock) {
            ws?.close()
            ws = null
            currentTurnLatch?.countDown()
            setupLatch?.countDown()
        }
    }
}
