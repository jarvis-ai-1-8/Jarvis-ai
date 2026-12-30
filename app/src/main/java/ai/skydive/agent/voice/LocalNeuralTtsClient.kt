package ai.skydive.agent.voice

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Zero-API-Key Local Neural TTS HTTP Client.
 *
 * Works seamlessly with:
 * - `server/chatterbox_tts_server.py` (MIT `resemble-ai/chatterbox`: Nano / Turbo / Multilingual-hi!)
 * - Any OpenAI-compatible local `/v1/audio/speech` endpoint (Kokoro-FastAPI, Piper HTTP, AllTalk, etc.)
 *
 * Uses strict short timeouts (180ms health probe / 6s synthesis) so Skydive immediately falls back
 * to Google Free Natural HD TTS if the local Mac/PC server is offline.
 */
object LocalNeuralTtsClient {

    const val DEFAULT_URL = "http://127.0.0.1:8880"
    const val DEFAULT_VOICE_ID = "en_f1"

    data class VoicePreset(
        val id: String,
        val name: String,
        val language: String,
        val style: String
    )

    // Mapped directly to the MIT Chatterbox demo reference voices (`multilingual_app.py` / `gradio_tts_turbo_app.py`)
    val CHATTERBOX_PRESETS: List<VoicePreset> = listOf(
        VoicePreset("en_f1", "Maya (English Warm)", "en", "Clear conversational female"),
        VoicePreset("podcast_f", "Sarah (Studio Podcast)", "en", "Turbo expressive podcast"),
        VoicePreset("hi_f1", "Priya (Hindi Natural)", "hi", "Expressive Hindi female"),
        VoicePreset("default", "Default Voice", "auto", "Model built-in voice")
    )

    fun normalizeBaseUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    fun isValidServerUrl(raw: String?): Boolean {
        val norm = normalizeBaseUrl(raw)
        if (norm.isEmpty()) return false
        return runCatching {
            val u = URL(norm)
            (u.protocol == "http" || u.protocol == "https") && !u.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun isReachable(baseUrl: String): Boolean {
        val norm = normalizeBaseUrl(baseUrl)
        if (!isValidServerUrl(norm)) return false
        return runCatching {
            val conn = (URL("$norm/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 180
                readTimeout = 200
            }
            val ok = conn.responseCode in 200..299
            conn.disconnect()
            ok
        }.getOrDefault(false)
    }

    /**
     * Synthesizes natural WAV/MP3 audio via OpenAI-compatible `POST /v1/audio/speech`
     * (supported by `server/chatterbox_tts_server.py`, Kokoro-FastAPI, and Piper HTTP).
     */
    fun synthesizeToFile(
        text: String,
        baseUrl: String,
        voiceId: String = DEFAULT_VOICE_ID,
        language: String = "en",
        outFile: File
    ): File? {
        val norm = normalizeBaseUrl(baseUrl)
        if (!isValidServerUrl(norm) || text.isBlank()) return null
        return runCatching {
            val payload = buildJsonObject {
                put("model", "chatterbox")
                put("input", text.trim())
                put("voice", voiceId.ifBlank { DEFAULT_VOICE_ID })
                put("language", language)
                put("response_format", "wav")
                put("speed", 1.0)
            }.toString()

            val conn = (URL("$norm/v1/audio/speech").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 300
                readTimeout = 4500
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "audio/wav, audio/mpeg, */*")
            }
            conn.outputStream.use { os ->
                os.write(payload.toByteArray(StandardCharsets.UTF_8))
                os.flush()
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return@runCatching null
            }
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output, bufferSize = 8192)
                }
            }
            conn.disconnect()
            if (outFile.exists() && outFile.length() > 256L) outFile else null
        }.getOrNull()
    }
}
