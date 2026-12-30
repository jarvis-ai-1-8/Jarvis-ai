package ai.skydive.agent.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Base64
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.BrainProviderType
import ai.skydive.agent.service.McpState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

enum class DetectedKeyKind(val label: String) {
    CARTESIA("Cartesia Sonic 3.6"),
    GEMINI("Google AI Studio (Gemini)"),
    OPENROUTER("OpenRouter Free"),
    GROQ("Groq Free"),
    UNKNOWN("Unknown")
}

data class SpeakerOption(
    val id: String,
    val name: String,
    val provider: DetectedKeyKind,
    val tag: String,
    val description: String,
    val gender: String = ""
)

data class KeyDetectionResult(
    val ok: Boolean,
    val kind: DetectedKeyKind,
    val speakers: List<SpeakerOption> = emptyList(),
    val message: String,
    val needsVoicePick: Boolean = false
)

/**
 * 1-Paste Smart Voice & AI Key Setup Hub (BYOK — zero hardcoded keys or personal voices).
 *
 * Detects Google AI Studio (`AQ.…` or `AIza…`) vs Cartesia (`sk_car_…`) vs OpenRouter/Groq keys
 * automatically, fetches/provides the full speaker catalog, lets the user preview and confirm
 * a speaker, and wires everything automatically with zero extra manual steps.
 */
object SmartVoiceKeyHub {

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var previewPlayer: MediaPlayer? = null

    /**
     * All 30 official Google Gemini prebuilt TTS voices (`prebuiltVoiceConfig.voiceName`).
     */
    val GEMINI_SPEAKERS: List<SpeakerOption> = listOf(
        SpeakerOption("Zephyr", "Zephyr", DetectedKeyKind.GEMINI, "Bright", "Bright, neutral & multilingual"),
        SpeakerOption("Puck", "Puck", DetectedKeyKind.GEMINI, "Upbeat", "Upbeat, lively & friendly"),
        SpeakerOption("Charon", "Charon", DetectedKeyKind.GEMINI, "Informative", "Calm, steady narrator"),
        SpeakerOption("Kore", "Kore", DetectedKeyKind.GEMINI, "Firm", "Firm, clear & grounded"),
        SpeakerOption("Fenrir", "Fenrir", DetectedKeyKind.GEMINI, "Excitable", "Bold & energetic"),
        SpeakerOption("Leda", "Leda", DetectedKeyKind.GEMINI, "Youthful", "Light, crisp & youthful"),
        SpeakerOption("Orus", "Orus", DetectedKeyKind.GEMINI, "Firm", "Composed & authoritative"),
        SpeakerOption("Aoede", "Aoede", DetectedKeyKind.GEMINI, "Breezy", "Smooth & conversational"),
        SpeakerOption("Callirrhoe", "Callirrhoe", DetectedKeyKind.GEMINI, "Easy-going", "Relaxed & natural"),
        SpeakerOption("Autonoe", "Autonoe", DetectedKeyKind.GEMINI, "Bright", "Clear & expressive"),
        SpeakerOption("Enceladus", "Enceladus", DetectedKeyKind.GEMINI, "Breathy", "Soft, warm & intimate"),
        SpeakerOption("Iapetus", "Iapetus", DetectedKeyKind.GEMINI, "Clear", "Crisp & articulate"),
        SpeakerOption("Umbriel", "Umbriel", DetectedKeyKind.GEMINI, "Easy-going", "Mellow & understated"),
        SpeakerOption("Algieba", "Algieba", DetectedKeyKind.GEMINI, "Smooth", "Balanced & velvety"),
        SpeakerOption("Despina", "Despina", DetectedKeyKind.GEMINI, "Smooth", "Fluid & welcoming"),
        SpeakerOption("Erinome", "Erinome", DetectedKeyKind.GEMINI, "Clear", "Direct & articulate"),
        SpeakerOption("Algenib", "Algenib", DetectedKeyKind.GEMINI, "Gravelly", "Deep & textured"),
        SpeakerOption("Rasalgethi", "Rasalgethi", DetectedKeyKind.GEMINI, "Informative", "Measured explainer tone"),
        SpeakerOption("Laomedeia", "Laomedeia", DetectedKeyKind.GEMINI, "Upbeat", "Cheerful & engaging"),
        SpeakerOption("Achernar", "Achernar", DetectedKeyKind.GEMINI, "Soft", "Gentle & reassuring"),
        SpeakerOption("Alnilam", "Alnilam", DetectedKeyKind.GEMINI, "Firm", "Confident & decisive"),
        SpeakerOption("Schedar", "Schedar", DetectedKeyKind.GEMINI, "Even", "Steady & consistent"),
        SpeakerOption("Gacrux", "Gacrux", DetectedKeyKind.GEMINI, "Mature", "Warm, mature presence"),
        SpeakerOption("Pulcherrima", "Pulcherrima", DetectedKeyKind.GEMINI, "Forward", "Polished & crisp"),
        SpeakerOption("Achird", "Achird", DetectedKeyKind.GEMINI, "Friendly", "Approachable companion"),
        SpeakerOption("Zubenelgenubi", "Zubenelgenubi", DetectedKeyKind.GEMINI, "Casual", "Natural everyday voice"),
        SpeakerOption("Vindemiatrix", "Vindemiatrix", DetectedKeyKind.GEMINI, "Gentle", "Calm & considerate"),
        SpeakerOption("Sadachbia", "Sadachbia", DetectedKeyKind.GEMINI, "Lively", "Animated & expressive"),
        SpeakerOption("Sadaltager", "Sadaltager", DetectedKeyKind.GEMINI, "Knowledgeable", "Trusted assistant tone"),
        SpeakerOption("Sulafat", "Sulafat", DetectedKeyKind.GEMINI, "Warm", "Rich & comforting")
    )

    private val EXTRACT_KEY_REGEX = Regex(
        "(sk_car_[A-Za-z0-9_-]{12,}|AQ\\.[A-Za-z0-9_-]{20,}|AIza[0-9A-Za-z_-]{25,}|sk-or-v1-[A-Za-z0-9_-]{16,}|gsk_[A-Za-z0-9_-]{16,})"
    )
    private val UUID_REGEX = Regex(
        "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"
    )
    private val PLACEHOLDER_VALUES = setOf(
        "generate", "your_api_key", "your-api-key", "api_key", "apikey",
        "paste_key_here", "enter_key", "<api_key>", "<key>", "sk_car_..."
    )

    fun isPlaceholderKey(rawInput: String): Boolean {
        val norm = rawInput.trim().trim('"', '\'', '`', ' ', '<', '>').lowercase()
        return norm in PLACEHOLDER_VALUES
    }

    fun extractVoiceUuid(rawInput: String): String? =
        UUID_REGEX.find(rawInput)?.groupValues?.getOrNull(1)?.lowercase()

    fun cleanPastedKey(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        EXTRACT_KEY_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }

        var s = trimmed
        if (s.contains("=")) {
            val left = s.substringBefore("=").trim().uppercase()
            if (left.contains("KEY") || left.contains("TOKEN") || left.contains("API")) {
                s = s.substringAfter("=").trim()
            }
        }
        if (s.regionMatches(0, "Authorization:", 0, 14, ignoreCase = true)) {
            s = s.substring(14).trim()
        }
        if (s.regionMatches(0, "X-API-Key:", 0, 10, ignoreCase = true)) {
            s = s.substring(10).trim()
        }
        if (s.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) {
            s = s.substring(7).trim()
        }
        return s.trim('"', '\'', '`', ' ', '\t', '\r', '\n')
    }

    fun detectProvider(rawKey: String): DetectedKeyKind {
        val k = cleanPastedKey(rawKey)
        if (k.isEmpty()) return DetectedKeyKind.UNKNOWN
        return when {
            k.startsWith("sk_car_") && k.length >= 16 -> DetectedKeyKind.CARTESIA
            (k.startsWith("AIza") && k.length >= 30) || (k.startsWith("AQ.") && k.length >= 24) -> DetectedKeyKind.GEMINI
            k.startsWith("sk-or-v1-") && k.length >= 24 -> DetectedKeyKind.OPENROUTER
            k.startsWith("gsk_") && k.length >= 24 -> DetectedKeyKind.GROQ
            else -> DetectedKeyKind.UNKNOWN
        }
    }

    fun verifyAndLoadSpeakers(context: Context, rawKey: String): KeyDetectionResult {
        val cleanKey = cleanPastedKey(rawKey)
        if (isPlaceholderKey(cleanKey)) {
            return KeyDetectionResult(
                ok = false,
                kind = DetectedKeyKind.UNKNOWN,
                message = "That looks like a placeholder (\"$cleanKey\"). Copy your real key from play.cartesia.ai/keys or aistudio.google.com/apikey."
            )
        }
        val kind = detectProvider(cleanKey)
        return when (kind) {
            DetectedKeyKind.CARTESIA -> {
                val res = CartesiaTtsClient.listVoices(cleanKey, limit = 100)
                if (!res.ok) {
                    KeyDetectionResult(
                        ok = false,
                        kind = kind,
                        message = res.errorMessage ?: "Couldn't verify Cartesia key."
                    )
                } else {
                    val speakers = res.voices.map { v ->
                        val friendlyLang = CartesiaTtsClient.friendlyLanguageLabel(v.language)
                        val niceGender = v.gender.replaceFirstChar { it.uppercase() }
                        SpeakerOption(
                            id = v.id,
                            name = v.name,
                            provider = DetectedKeyKind.CARTESIA,
                            tag = friendlyLang,
                            description = v.description.ifBlank {
                                listOf(friendlyLang, niceGender, "Sonic 3.6").filter { it.isNotBlank() }.joinToString(" · ")
                            },
                            gender = niceGender
                        )
                    }
                    KeyDetectionResult(
                        ok = true,
                        kind = kind,
                        speakers = speakers,
                        message = "Cartesia Sonic 3.6 ready! Pick from ${speakers.size} speakers.",
                        needsVoicePick = true
                    )
                }
            }

            DetectedKeyKind.GEMINI -> {
                val checkError = verifyGeminiKey(cleanKey)
                if (checkError != null) {
                    KeyDetectionResult(
                        ok = false,
                        kind = kind,
                        message = checkError
                    )
                } else {
                    // Always save dedicated Gemini Brain + Silent Zero-Beep Mic immediately!
                    AgentPrefs.setDedicatedGeminiApiKey(context, cleanKey)
                    AgentPrefs.setBrainProvider(context, BrainProviderType.GEMINI_FREE)
                    AgentPrefs.setBrainApiKey(context, cleanKey)
                    clearTransientCooldowns()

                    // Dual-Key Coexistence: keep Cartesia Sonic 3.6 voice active if already configured!
                    if (AgentPrefs.hasCartesiaConfigured(context)) {
                        AgentPrefs.setActiveVoiceProvider(context, "cartesia")
                        McpState.appendLog("Gemini Brain + Silent Mic paired with Cartesia Sonic 3.6 voice")
                        KeyDetectionResult(
                            ok = true,
                            kind = kind,
                            speakers = emptyList(),
                            message = "Google Gemini Brain connected! Paired with your Cartesia Sonic 3.6 voice.",
                            needsVoicePick = false
                        )
                    } else {
                        KeyDetectionResult(
                            ok = true,
                            kind = kind,
                            speakers = GEMINI_SPEAKERS,
                            message = "Google AI Studio ready! Gemini 3.8 Live call + ${GEMINI_SPEAKERS.size} voices unlocked.",
                            needsVoicePick = true
                        )
                    }
                }
            }

            DetectedKeyKind.OPENROUTER -> {
                AgentPrefs.setBrainProvider(context, BrainProviderType.OPENROUTER_FREE)
                AgentPrefs.setBrainApiKey(context, cleanKey)
                McpState.appendLog("Auto-configured OpenRouter Free brain")
                KeyDetectionResult(
                    ok = true,
                    kind = kind,
                    message = "OpenRouter key saved for JARVIS AI Brain! Paste a Gemini or Cartesia key anytime to upgrade voice."
                )
            }

            DetectedKeyKind.GROQ -> {
                AgentPrefs.setBrainProvider(context, BrainProviderType.GROQ_FREE)
                AgentPrefs.setBrainApiKey(context, cleanKey)
                McpState.appendLog("Auto-configured Groq Free brain")
                KeyDetectionResult(
                    ok = true,
                    kind = kind,
                    message = "Groq key saved for JARVIS AI Brain! Paste a Gemini or Cartesia key anytime to upgrade voice."
                )
            }

            DetectedKeyKind.UNKNOWN -> KeyDetectionResult(
                ok = false,
                kind = DetectedKeyKind.UNKNOWN,
                message = "Paste a Google AI Studio key (AQ.… / AIza…) or Cartesia key (sk_car_…)."
            )
        }
    }

    fun applyAndActivateSelection(
        context: Context,
        apiKey: String,
        speaker: SpeakerOption
    ) {
        val cleanKey = cleanPastedKey(apiKey)
        when (speaker.provider) {
            DetectedKeyKind.CARTESIA -> {
                AgentPrefs.setCartesiaApiKey(context, cleanKey)
                AgentPrefs.setCartesiaModelId(context, CartesiaTtsClient.DEFAULT_MODEL_ID)
                AgentPrefs.setCartesiaVoiceId(context, speaker.id)
                AgentPrefs.setCartesiaVoiceName(context, speaker.name)
                AgentPrefs.setCartesiaEnabled(context, true)
                AgentPrefs.setActiveVoiceProvider(context, "cartesia")
                McpState.appendLog("Voice active: Cartesia Sonic 3.6 · ${speaker.name}")
            }

            DetectedKeyKind.GEMINI -> {
                AgentPrefs.setDedicatedGeminiApiKey(context, cleanKey)
                AgentPrefs.setBrainProvider(context, BrainProviderType.GEMINI_FREE)
                AgentPrefs.setBrainApiKey(context, cleanKey)
                AgentPrefs.setGeminiVoiceName(context, speaker.id)
                AgentPrefs.setCloudNeuralTtsEnabled(context, true)
                AgentPrefs.setCartesiaEnabled(context, false)
                AgentPrefs.setActiveVoiceProvider(context, "gemini")
                clearTransientCooldowns()
                McpState.appendLog("AI & Voice active: Gemini · ${speaker.name}")
            }

            else -> Unit
        }
    }

    fun clearVoiceKeys(context: Context) {
        AgentPrefs.setCartesiaApiKey(context, "")
        AgentPrefs.setCartesiaVoiceId(context, "")
        AgentPrefs.setCartesiaVoiceName(context, "")
        AgentPrefs.setCartesiaEnabled(context, false)
        AgentPrefs.setCloudNeuralTtsEnabled(context, false)
        AgentPrefs.setActiveVoiceProvider(context, "offline")
        McpState.appendLog("Switched back to offline HD voice")
    }

    private fun verifyGeminiKey(apiKey: String): String? = try {
        val models = ai.skydive.agent.brain.GeminiModelDiscovery.catalog(apiKey)
        if (models.live.isEmpty() && models.search.isEmpty() && models.tts.isEmpty()) "No compatible Gemini models on this key." else null
    } catch (e: Exception) {
        e.message?.takeIf { it.startsWith("Gemini models HTTP") } ?: "Couldn't list Google AI Studio models."
    }

    /**
     * Ordered Gemini TTS fallback chain (current supported 3.8 models first; preview models last).
     */
    val GEMINI_TTS_MODELS: List<String> = listOf(
        "gemini-3.8-flash-lite-tts",
        "gemini-3.8-flash-tts",
        "gemini-3.1-flash-tts-preview",
        "gemini-2.5-flash-preview-tts"
    )

    @Volatile
    private var lastWorkingGeminiTtsModel: String? = null
    private val geminiTtsCooldownUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun clearTransientCooldowns() {
        geminiTtsCooldownUntil.clear()
    }

    fun areAllGeminiTtsModelsOnCooldown(): Boolean {
        val now = System.currentTimeMillis()
        return GEMINI_TTS_MODELS.all { (geminiTtsCooldownUntil[it] ?: 0L) > now }
    }

    fun synthesizeGeminiWav(
        text: String,
        apiKey: String,
        voiceName: String,
        outFile: File
    ): File? = synthesizeGeminiWavWithError(text, apiKey, voiceName, outFile).first

    fun synthesizeGeminiWavWithError(
        text: String,
        apiKey: String,
        voiceName: String,
        outFile: File
    ): Pair<File?, String?> {
        val cleanKey = cleanPastedKey(apiKey)
        if (cleanKey.isEmpty()) return null to "Missing Gemini API key."
        if (!JarvisSessionManager.isNetworkAvailable()) {
            return null to "Network offline — waiting for internet connection."
        }
        val safeVoice = voiceName.trim().ifEmpty { AgentPrefs.DEFAULT_GEMINI_VOICE }
        val payload = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", text) })
                                }
                            )
                        }
                    )
                }
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                    put(
                        "speechConfig",
                        buildJsonObject {
                            put(
                                "voiceConfig",
                                buildJsonObject {
                                    put(
                                        "prebuiltVoiceConfig",
                                        buildJsonObject {
                                            put("voiceName", safeVoice)
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            )
        }.toString()

        val now = System.currentTimeMillis()
        val available = ai.skydive.agent.brain.GeminiModelDiscovery.ttsModels(cleanKey)
        if (available.isEmpty()) return null to "No Gemini speech model available."
        val orderedModels = buildList {
            lastWorkingGeminiTtsModel?.takeIf { it in available }?.let { if ((geminiTtsCooldownUntil[it] ?: 0L) <= now) add(it) }
            available.sortedBy { GEMINI_TTS_MODELS.indexOf(it).let { i -> if(i<0) Int.MAX_VALUE else i } }.forEach { m ->
                if (m != lastWorkingGeminiTtsModel && (geminiTtsCooldownUntil[m] ?: 0L) <= now) add(m)
            }
        }
        if (orderedModels.isEmpty()) {
            return null to "All Gemini TTS models are cooling down after quota errors."
        }

        var lastError: String? = null
        var networkIoFailures = 0
        for (model in orderedModels) {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val attempt = runCatching {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4000
                    readTimeout = 10000
                    doOutput = true
                    setRequestProperty("x-goog-api-key", cleanKey)
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Connection", "keep-alive")
                }
                conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errBody = conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                    conn.disconnect()
                    ai.skydive.agent.brain.GeminiModelDiscovery.httpError(code,model)
                    val coolMs = when (code) {
                        404 -> 30L * 60_000L
                        429 -> 3L * 60_000L
                        else -> 30_000L
                    }
                    geminiTtsCooldownUntil[model] = System.currentTimeMillis() + coolMs
                    val apiMsg = runCatching {
                        json.parseToJsonElement(errBody).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    }.getOrNull()
                    return@runCatching null to (apiMsg?.take(140) ?: "$model returned HTTP $code")
                }
                val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }

                val root = json.parseToJsonElement(body).jsonObject
                val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("content")?.jsonObject
                    ?.get("parts")?.jsonArray
                val inlineData = parts
                    ?.firstOrNull { it.jsonObject["inlineData"] != null }
                    ?.jsonObject
                    ?.get("inlineData")?.jsonObject
                    ?: return@runCatching null to "$model returned no audio data."

                val b64 = inlineData["data"]?.jsonPrimitive?.contentOrNull
                    ?: return@runCatching null to "$model returned empty audio bytes."
                val mime = inlineData["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val rawBytes = Base64.decode(b64, Base64.DEFAULT)
                val alreadyRiff = rawBytes.size >= 4 &&
                    rawBytes[0] == 'R'.code.toByte() &&
                    rawBytes[1] == 'I'.code.toByte() &&
                    rawBytes[2] == 'F'.code.toByte() &&
                    rawBytes[3] == 'F'.code.toByte()
                val sampleRate = Regex("rate=(\\d+)").find(mime)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 24000
                val pcmWriteLen = if (alreadyRiff) rawBytes.size else (rawBytes.size and 1.inv())

                FileOutputStream(outFile).use { fos ->
                    if (!alreadyRiff) {
                        fos.write(wrapPcm24kMono16BitAsWavHeader(pcmWriteLen, sampleRate))
                    }
                    if (pcmWriteLen > 0) {
                        fos.write(rawBytes, 0, pcmWriteLen)
                    }
                }
                if (outFile.exists() && outFile.length() > 128L) {
                    outFile to null
                } else {
                    null to "$model produced empty WAV file."
                }
            }.getOrElse { e ->
                networkIoFailures++
                // Do not poison all 4 models for 2 minutes on a transient offline IO drop
                null to (e.message ?: "$model request failed.")
            }

            if (attempt.first != null) {
                lastWorkingGeminiTtsModel = model
                geminiTtsCooldownUntil.remove(model)
                return attempt
            }
            lastError = attempt.second
            if (networkIoFailures >= 2) break
        }
        runCatching { outFile.delete() }
        return null to (lastError ?: "Gemini voice synthesis failed.")
    }

    fun synthesizePreviewToFile(
        context: Context,
        apiKey: String,
        speaker: SpeakerOption,
        sampleText: String,
        languageTag: String,
        speed: Float = AgentPrefs.getCartesiaSpeed(context),
        volume: Float = AgentPrefs.getCartesiaVolume(context)
    ): Pair<File?, String?> {
        val outFile = File(context.cacheDir, "voice_preview_${System.currentTimeMillis()}.wav")
        return when (speaker.provider) {
            DetectedKeyKind.CARTESIA -> {
                val lang = CartesiaTtsClient.resolveLanguageCode(sampleText, languageTag)
                val res = CartesiaTtsClient.synthesizeWav(
                    text = sampleText,
                    apiKey = apiKey,
                    voiceId = speaker.id,
                    language = lang,
                    modelId = CartesiaTtsClient.DEFAULT_MODEL_ID,
                    speed = speed,
                    volume = volume,
                    outFile = outFile
                )
                if (res.ok && res.wavFile != null) res.wavFile to null
                else null to (res.errorMessage ?: "Preview failed.")
            }

            DetectedKeyKind.GEMINI -> {
                val (f, err) = synthesizeGeminiWavWithError(sampleText, apiKey, speaker.id, outFile)
                if (f != null) f to null
                else null to (err ?: "Gemini preview failed — try another speaker.")
            }

            else -> null to "No voice preview for this provider."
        }
    }

    fun stopPreview() {
        runCatching {
            previewPlayer?.stop()
            previewPlayer?.release()
        }
        previewPlayer = null
    }

    fun playPreviewFileOnMain(wavFile: File, onFinished: () -> Unit = {}) {
        stopPreview()
        McpState.stopLocalFeedback()
        runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(wavFile.absolutePath)
                setOnPreparedListener { player ->
                    if (previewPlayer === player) {
                        player.start()
                    } else {
                        runCatching { player.release() }
                        runCatching { wavFile.delete() }
                    }
                }
                setOnCompletionListener { player ->
                    runCatching { player.release() }
                    runCatching { wavFile.delete() }
                    if (previewPlayer === player) previewPlayer = null
                    onFinished()
                }
                setOnErrorListener { player, _, _ ->
                    runCatching { player.release() }
                    runCatching { wavFile.delete() }
                    if (previewPlayer === player) previewPlayer = null
                    onFinished()
                    true
                }
            }
            previewPlayer = mp
            mp.prepareAsync()
        }.onFailure {
            runCatching { wavFile.delete() }
            onFinished()
        }
    }

    private fun wrapPcm24kMono16BitAsWavHeader(pcmDataLen: Int, sampleRate: Int = 24000): ByteArray {
        val totalDataLen = pcmDataLen + 36
        val byteRate = sampleRate * 2
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, totalDataLen)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16)
        header[20] = 1; header[21] = 0
        header[22] = 1; header[23] = 0
        writeIntLE(header, 24, sampleRate)
        writeIntLE(header, 28, byteRate)
        header[32] = 2; header[33] = 0
        header[34] = 16; header[35] = 0
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeIntLE(header, 40, pcmDataLen)
        return header
    }

    private fun writeIntLE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
