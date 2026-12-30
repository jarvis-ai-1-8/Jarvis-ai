package ai.skydive.agent.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class CartesiaVoiceOption(
    val id: String,
    val name: String,
    val language: String,
    val description: String = "",
    val gender: String = "",
    val locale: String = ""
)

data class CartesiaVoicesResult(
    val ok: Boolean,
    val voices: List<CartesiaVoiceOption> = emptyList(),
    val errorMessage: String? = null,
    val statusCode: Int = 0
)

data class CartesiaSynthResult(
    val ok: Boolean,
    val wavFile: File? = null,
    val errorMessage: String? = null,
    val statusCode: Int = 0
)

/**
 * Pure HTTPS + Keep-Alive Cartesia Sonic 3.6 Speech Client (BYOK — zero hardcoded API keys or personal voice IDs).
 *
 * Follows Cartesia `2026-08-14` API specification:
 * - Endpoint base: `https://api.cartesia.ai` (HTTPS only, Keep-Alive socket pooling enabled)
 * - Pinned header: `Cartesia-Version: 2026-08-14`
 * - Auth header: `X-API-Key: <user_key>` (never logged)
 * - Model: `sonic-3.6`
 * - Voice: UUID string directly (`"voice": "<id>"`)
 * - Audio format: `pcm_s16le` @ 44.1 kHz
 */
object CartesiaTtsClient {

    const val BASE_URL = "https://api.cartesia.ai"
    const val API_VERSION = "2026-08-14"
    const val DEFAULT_MODEL_ID = "sonic-3.6"
    const val DEFAULT_SAMPLE_RATE = 44100
    const val DEFAULT_SPEED = 1.0f
    const val DEFAULT_VOLUME = 1.0f
    const val SPEED_MIN = 0.6f
    const val SPEED_MAX = 1.5f
    const val VOLUME_MIN = 0.5f
    const val VOLUME_MAX = 2.0f

    private val json = Json { ignoreUnknownKeys = true }
    private val activeStreamConn = AtomicReference<HttpURLConnection?>(null)

    /**
     * Immediately disconnects any active HTTP/1.1 streaming TTS socket so `inputStream.read()`
     * unblocks in `<5 ms` during barge-in instead of waiting for `readTimeout`.
     */
    fun abortActiveStream() {
        val conn = activeStreamConn.getAndSet(null) ?: return
        runCatching { conn.disconnect() }
    }

    fun friendlyLanguageLabel(code: String): String = when (code.trim().lowercase().substringBefore('-').substringBefore('_')) {
        "hi" -> "Hindi"
        "en" -> "English"
        "ne" -> "Nepali"
        "es" -> "Spanish"
        "fr" -> "French"
        "de" -> "German"
        "ja" -> "Japanese"
        "pt" -> "Portuguese"
        "it" -> "Italian"
        "ko" -> "Korean"
        "zh" -> "Chinese"
        "ar" -> "Arabic"
        "ru" -> "Russian"
        "bn" -> "Bengali"
        "ta" -> "Tamil"
        "te" -> "Telugu"
        "mr" -> "Marathi"
        "gu" -> "Gujarati"
        "pa" -> "Punjabi"
        else -> code.trim().uppercase().ifEmpty { "Multilingual" }
    }

    fun resolveLanguageCode(text: String, languageTag: String): String =
        ai.skydive.agent.core.UniversalLanguageRouter.detectLanguageCode(text, languageTag)

    internal fun buildTtsPayload(
        transcript: String,
        voiceId: String,
        modelId: String = DEFAULT_MODEL_ID,
        container: String = "wav",
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        language: String = "en",
        speed: Float = DEFAULT_SPEED,
        volume: Float = DEFAULT_VOLUME
    ): String {
        val clampedSpeed = kotlin.math.round(speed.coerceIn(SPEED_MIN, SPEED_MAX) * 100f) / 100f
        val clampedVolume = kotlin.math.round(volume.coerceIn(VOLUME_MIN, VOLUME_MAX) * 100f) / 100f
        val safeModel = modelId.trim().let {
            if (it.isEmpty() || it.equals("sonic-3", ignoreCase = true)) DEFAULT_MODEL_ID else it
        }
        return buildJsonObject {
            put("model_id", safeModel)
            put("transcript", transcript.trim())
            put("voice", voiceId.trim())
            put(
                "output_format",
                buildJsonObject {
                    put("container", container)
                    put("encoding", "pcm_s16le")
                    put("sample_rate", sampleRate)
                }
            )
            if (language.isNotBlank()) {
                put("language", language.trim())
                if (language.trim().equals("hi", ignoreCase = true)) {
                    put("normalization", "en-IN")
                }
            }
            put(
                "generation_config",
                buildJsonObject {
                    put("speed", clampedSpeed.toDouble())
                    put("volume", clampedVolume.toDouble())
                }
            )
        }.toString()
    }

    internal fun parseVoicesJson(rawBody: String): List<CartesiaVoiceOption> {
        val root = runCatching { json.parseToJsonElement(rawBody) }.getOrNull() ?: return emptyList()
        val array: JsonArray = when {
            root is JsonArray -> root
            else -> runCatching { root.jsonObject["data"]?.jsonArray }.getOrNull() ?: return emptyList()
        }
        val out = ArrayList<CartesiaVoiceOption>(array.size)
        for (el in array) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) continue
            val lang = obj["language"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "en" }
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val gender = obj["gender"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val locale = obj["locale"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            out.add(
                CartesiaVoiceOption(
                    id = id,
                    name = name,
                    language = lang,
                    description = desc,
                    gender = gender,
                    locale = locale
                )
            )
        }
        return out
    }

    internal fun parseErrorJson(statusCode: Int, rawBody: String): String {
        val structured = runCatching {
            val obj = json.parseToJsonElement(rawBody).jsonObject
            obj["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }.getOrNull()

        return when {
            !structured.isNullOrBlank() -> structured
            statusCode == 401 -> "Invalid Cartesia API key (401). Copy your key from play.cartesia.ai/keys."
            statusCode == 429 -> "Cartesia rate limit or quota reached (429)."
            rawBody.isNotBlank() -> rawBody.trim().take(160)
            else -> "Cartesia HTTP $statusCode"
        }
    }

    fun listVoices(apiKey: String, limit: Int = 100): CartesiaVoicesResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return CartesiaVoicesResult(false, errorMessage = "Enter your Cartesia API key first.")
        }
        val capped = limit.coerceIn(1, 100)
        return runCatching {
            val conn = (URL("$BASE_URL/voices?limit=$capped").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 7000
                setRequestProperty("X-API-Key", cleanKey)
                setRequestProperty("Cartesia-Version", API_VERSION)
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "keep-alive")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                conn.disconnect()
                CartesiaVoicesResult(
                    ok = false,
                    errorMessage = parseErrorJson(code, body),
                    statusCode = code
                )
            } else {
                val parsed = parseVoicesJson(body)
                if (parsed.isEmpty()) {
                    CartesiaVoicesResult(false, errorMessage = "No voices returned by Cartesia.", statusCode = code)
                } else {
                    CartesiaVoicesResult(true, voices = parsed, statusCode = code)
                }
            }
        }.getOrElse { e ->
            CartesiaVoicesResult(false, errorMessage = e.message ?: "Couldn't reach api.cartesia.ai.")
        }
    }

    fun synthesizeWav(
        text: String,
        apiKey: String,
        voiceId: String,
        language: String = "en",
        modelId: String = DEFAULT_MODEL_ID,
        speed: Float = DEFAULT_SPEED,
        volume: Float = DEFAULT_VOLUME,
        outFile: File
    ): CartesiaSynthResult {
        val cleanKey = apiKey.trim()
        val cleanVoiceId = voiceId.trim()
        val cleanText = text.trim()
        if (cleanKey.isEmpty()) return CartesiaSynthResult(false, errorMessage = "Missing Cartesia API key.")
        if (cleanVoiceId.isEmpty()) return CartesiaSynthResult(false, errorMessage = "Select or enter a Cartesia Voice ID.")
        if (cleanText.isEmpty()) return CartesiaSynthResult(false, errorMessage = "Empty transcript.")

        val payload = buildTtsPayload(
            transcript = cleanText,
            voiceId = cleanVoiceId,
            modelId = modelId,
            container = "wav",
            sampleRate = DEFAULT_SAMPLE_RATE,
            language = language,
            speed = speed,
            volume = volume
        )

        return runCatching {
            val conn = (URL("$BASE_URL/tts/bytes").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3500
                readTimeout = 8000
                doOutput = true
                setRequestProperty("X-API-Key", cleanKey)
                setRequestProperty("Cartesia-Version", API_VERSION)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Connection", "keep-alive")
            }
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                conn.disconnect()
                return@runCatching CartesiaSynthResult(
                    ok = false,
                    errorMessage = parseErrorJson(code, errBody),
                    statusCode = code
                )
            }

            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { fos ->
                    input.copyTo(fos)
                }
            }

            if (outFile.exists() && outFile.length() > 128L) {
                CartesiaSynthResult(true, wavFile = outFile, statusCode = code)
            } else {
                runCatching { outFile.delete() }
                CartesiaSynthResult(false, errorMessage = "Cartesia returned empty audio.", statusCode = code)
            }
        }.getOrElse { e ->
            runCatching { outFile.delete() }
            CartesiaSynthResult(false, errorMessage = e.message ?: "Cartesia connection failed.")
        }
    }

    /**
     * Streams raw 44.1 kHz 16-bit mono PCM chunks over HTTP/1.1 Keep-Alive into [onPcmChunk]
     * without allocating a separate AudioTrack per clause, enabling gapless multi-sentence speech.
     */
    fun streamPcmChunks(
        text: String,
        apiKey: String,
        voiceId: String,
        language: String = "en",
        modelId: String = DEFAULT_MODEL_ID,
        speed: Float = DEFAULT_SPEED,
        volume: Float = DEFAULT_VOLUME,
        cancelled: AtomicBoolean,
        onPcmChunk: (ByteArray) -> Unit,
        onError: (String) -> Unit = {}
    ): Boolean {
        val cleanKey = apiKey.trim()
        val cleanVoiceId = voiceId.trim()
        val cleanText = text.trim()
        if (cleanKey.isEmpty() || cleanVoiceId.isEmpty() || cleanText.isEmpty()) return false

        val payload = buildTtsPayload(
            transcript = cleanText,
            voiceId = cleanVoiceId,
            modelId = modelId,
            container = "raw",
            sampleRate = DEFAULT_SAMPLE_RATE,
            language = language,
            speed = speed,
            volume = volume
        )

        var lastErr = "Cartesia connection failed."
        for (attempt in 0..1) {
            if (cancelled.get()) return false
            var conn: HttpURLConnection? = null
            var receivedAny = false
            try {
                val opened = (URL("$BASE_URL/tts/bytes").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4500
                    readTimeout = 9000
                    doOutput = true
                    setRequestProperty("X-API-Key", cleanKey)
                    setRequestProperty("Cartesia-Version", API_VERSION)
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Connection", "keep-alive")
                }
                conn = opened
                activeStreamConn.set(opened)
                if (cancelled.get()) {
                    opened.disconnect()
                    return false
                }

                opened.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
                val code = opened.responseCode
                if (code !in 200..299 || cancelled.get()) {
                    if (code !in 200..299) {
                        val errBody = runCatching {
                            opened.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                        }.getOrDefault("")
                        lastErr = parseErrorJson(code, errBody)
                    }
                    opened.disconnect()
                    val retryable = code == 429 || code in setOf(500, 502, 503, 504)
                    if (!retryable || attempt == 1 || cancelled.get()) {
                        if (!cancelled.get()) onError(lastErr)
                        return false
                    }
                    runCatching { Thread.sleep(220L) }
                    continue
                }

                val buf = ByteArray(4096)
                opened.inputStream.use { input ->
                    while (!cancelled.get()) {
                        val r = input.read(buf)
                        if (r == -1) break
                        if (r <= 0) continue
                        receivedAny = true
                        if (!cancelled.get()) {
                            onPcmChunk(buf.copyOf(r))
                        }
                    }
                }
                if (cancelled.get()) {
                    runCatching { opened.disconnect() }
                }
                return receivedAny
            } catch (t: Throwable) {
                runCatching { conn?.disconnect() }
                if (cancelled.get()) return false
                lastErr = t.message ?: "Cartesia network error."
                if (receivedAny) return true
                if (attempt == 1) {
                    onError(lastErr)
                    return false
                }
                runCatching { Thread.sleep(180L) }
            } finally {
                activeStreamConn.compareAndSet(conn, null)
            }
        }
        if (!cancelled.get()) onError(lastErr)
        return false
    }

    private fun computePcm16Amplitude(pcm: ByteArray, length: Int): Float {
        if (length < 2) return 0f
        var sumSq = 0.0
        val samples = length / 2
        var i = 0
        while (i + 1 < length) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val norm = sample / 32768.0
            sumSq += norm * norm
            i += 2
        }
        val rms = kotlin.math.sqrt(sumSq / samples).toFloat()
        return (rms * 3.4f).coerceIn(0f, 1f)
    }

    fun playCachedPcmToAudioTrack(
        pcmFile: File,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        cancelled: AtomicBoolean,
        onTrackCreated: (AudioTrack?) -> Unit,
        onFirstAudio: () -> Unit,
        onAmplitude: (Float) -> Unit = {}
    ): Boolean {
        if (!pcmFile.exists() || pcmFile.length() < 128L || cancelled.get()) return false
        var track: AudioTrack? = null
        var started = false
        var totalBytes = 0L
        var carryOdd = -1
        return try {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val built = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (built.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { built.release() }
                return false
            }
            track = built
            onTrackCreated(built)

            val buf = ByteArray(4096)
            var lastAmpMs = 0L
            pcmFile.inputStream().use { input ->
                while (!cancelled.get()) {
                    val r = input.read(buf)
                    if (r == -1) break
                    if (r <= 0) continue
                    val merged = if (carryOdd >= 0) {
                        ByteArray(r + 1).also {
                            it[0] = carryOdd.toByte()
                            System.arraycopy(buf, 0, it, 1, r)
                        }
                    } else {
                        buf.copyOf(r)
                    }
                    val evenLen = if ((merged.size and 1) == 1) {
                        carryOdd = merged[merged.size - 1].toInt() and 0xFF
                        merged.size - 1
                    } else {
                        carryOdd = -1
                        merged.size
                    }
                    if (evenLen <= 0) continue
                    if (!started) {
                        started = true
                        built.play()
                        onFirstAudio()
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastAmpMs >= 40L) {
                        lastAmpMs = now
                        onAmplitude(computePcm16Amplitude(merged, evenLen))
                    }
                    val w = built.write(merged, 0, evenLen)
                    if (w > 0) totalBytes += w
                }
            }
            if (started && !cancelled.get()) {
                val totalFrames = totalBytes / 2L
                runCatching { built.stop() }
                var waited = 0
                while (!cancelled.get() && waited < 1200) {
                    val head = runCatching { built.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(totalFrames)
                    if (head >= totalFrames) break
                    Thread.sleep(20L)
                    waited += 20
                }
            }
            onAmplitude(0f)
            started
        } catch (_: Throwable) {
            onAmplitude(0f)
            started
        } finally {
            onTrackCreated(null)
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }

    fun streamPcmToAudioTrack(
        text: String,
        apiKey: String,
        voiceId: String,
        language: String = "en",
        modelId: String = DEFAULT_MODEL_ID,
        speed: Float = DEFAULT_SPEED,
        volume: Float = DEFAULT_VOLUME,
        cancelled: AtomicBoolean,
        cacheFile: File? = null,
        onTrackCreated: (AudioTrack?) -> Unit,
        onFirstAudio: () -> Unit,
        onAmplitude: (Float) -> Unit = {},
        onError: (String) -> Unit = {}
    ): Boolean {
        val sampleRate = DEFAULT_SAMPLE_RATE
        var track: AudioTrack? = null
        var cacheOut: FileOutputStream? = null
        val tmpCache = cacheFile?.let { File(it.parentFile, "${it.name}.tmp") }
        var started = false
        var totalBytesWritten = 0L
        var carryOdd = -1
        var lastAmpMs = 0L

        return try {
            if (tmpCache != null) {
                runCatching {
                    tmpCache.parentFile?.mkdirs()
                    cacheOut = FileOutputStream(tmpCache)
                }
            }
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val built = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (built.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { built.release() }
                onError("AudioTrack failed to initialize.")
                return false
            }
            track = built
            onTrackCreated(built)

            val ok = streamPcmChunks(
                text = text,
                apiKey = apiKey,
                voiceId = voiceId,
                language = language,
                modelId = modelId,
                speed = speed,
                volume = volume,
                cancelled = cancelled,
                onPcmChunk = { chunk ->
                    val merged = if (carryOdd >= 0) {
                        ByteArray(chunk.size + 1).also {
                            it[0] = carryOdd.toByte()
                            System.arraycopy(chunk, 0, it, 1, chunk.size)
                        }
                    } else chunk
                    val evenLen = if (merged.size and 1 == 1) {
                        carryOdd = merged[merged.size - 1].toInt() and 0xFF
                        merged.size - 1
                    } else {
                        carryOdd = -1
                        merged.size
                    }
                    if (evenLen > 0 && !cancelled.get()) {
                        if (!started) {
                            started = true
                            built.play()
                            onFirstAudio()
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastAmpMs >= 40L) {
                            lastAmpMs = now
                            onAmplitude(computePcm16Amplitude(merged, evenLen))
                        }
                        runCatching { cacheOut?.write(merged, 0, evenLen) }
                        val w = built.write(merged, 0, evenLen)
                        if (w > 0) totalBytesWritten += w
                    }
                },
                onError = onError
            )

            if (started && !cancelled.get()) {
                val totalFrames = totalBytesWritten / 2L
                runCatching { built.stop() }
                var waited = 0
                while (!cancelled.get() && waited < 1200) {
                    val head = runCatching { built.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(totalFrames)
                    if (head >= totalFrames) break
                    Thread.sleep(20L)
                    waited += 20
                }
            }
            onAmplitude(0f)
            runCatching { cacheOut?.flush(); cacheOut?.close() }
            if (tmpCache != null && cacheFile != null) {
                if (ok && !cancelled.get() && tmpCache.length() > 1024L) {
                    runCatching {
                        if (cacheFile.exists()) cacheFile.delete()
                        tmpCache.renameTo(cacheFile)
                    }
                } else {
                    runCatching { tmpCache.delete() }
                }
            }
            started && ok
        } finally {
            runCatching { cacheOut?.close() }
            onTrackCreated(null)
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }
}
