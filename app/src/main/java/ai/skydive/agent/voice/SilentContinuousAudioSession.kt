package ai.skydive.agent.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import androidx.core.content.ContextCompat
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.VoiceLanguagePref
import ai.skydive.agent.service.McpState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.log10
import kotlin.math.max

/**
 * Zero-Beep Continuous Audio Capture Session (`AudioRecord` + Hardware AEC/NS/AGC + VAD).
 *
 * Completely eliminates Android's mandatory `SpeechRecognizer` OS Accessibility chime
 * (`"too-doo / doo-dum"`) by capturing 16 kHz mono PCM directly via `AudioRecord` and
 * transcribing real speech utterances via Gemini multimodal audio (`audio/wav`).
 */
class SilentContinuousAudioSession(
    private val context: Context
) {
    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SAMPLES = 320 // 20 ms @ 16 kHz
        internal fun preRollStart(writeIndex: Int, filled: Int, capacity: Int): Int =
            (writeIndex - filled + capacity) % capacity

        private const val PREROLL_FRAMES = 20 // 400 ms pre-roll ring buffer
        private const val MIN_UTTERANCE_FRAMES = 10 // >= 200 ms real speech
        private const val MAX_UTTERANCE_FRAMES = 750 // 15 s max single utterance
        private const val POST_TTS_TAIL_GUARD_MS = 180L

        private val HALLUCINATION_NOISE = setOf(
            ".", "..", "...", "?", "!", "uh", "um", "hmm", "hm", "ah", "oh",
            "[noise]", "[silence]", "[music]", "(noise)", "(silence)", "silence", "noise",
            "empty string", "nothing", "none",
            "¿qué?", "que", "qué", "ja", "nein", "merci", "grazie", "wie"
        )

        private val json = Json { ignoreUnknownKeys = true }

        internal fun encodePcm16MonoToWav(samples: ShortArray, length: Int = samples.size): ByteArray {
            val safeLen = length.coerceIn(0, samples.size)
            val pcmByteLen = safeLen * 2
            val out = ByteArray(44 + pcmByteLen)
            val byteRate = SAMPLE_RATE_HZ * 2

            out[0] = 'R'.code.toByte(); out[1] = 'I'.code.toByte(); out[2] = 'F'.code.toByte(); out[3] = 'F'.code.toByte()
            writeIntLE(out, 4, 36 + pcmByteLen)
            out[8] = 'W'.code.toByte(); out[9] = 'A'.code.toByte(); out[10] = 'V'.code.toByte(); out[11] = 'E'.code.toByte()
            out[12] = 'f'.code.toByte(); out[13] = 'm'.code.toByte(); out[14] = 't'.code.toByte(); out[15] = ' '.code.toByte()
            writeIntLE(out, 16, 16)
            out[20] = 1; out[21] = 0
            out[22] = 1; out[23] = 0
            writeIntLE(out, 24, SAMPLE_RATE_HZ)
            writeIntLE(out, 28, byteRate)
            out[32] = 2; out[33] = 0
            out[34] = 16; out[35] = 0
            out[36] = 'd'.code.toByte(); out[37] = 'a'.code.toByte(); out[38] = 't'.code.toByte(); out[39] = 'a'.code.toByte()
            writeIntLE(out, 40, pcmByteLen)

            var byteIdx = 44
            for (i in 0 until safeLen) {
                val v = samples[i].toInt()
                out[byteIdx++] = (v and 0xFF).toByte()
                out[byteIdx++] = ((v ushr 8) and 0xFF).toByte()
            }
            return out
        }

        internal fun sanitizeTranscript(raw: String): String {
            val cleaned = raw.trim().trim('"', '\'', '`').trim()
            val norm = cleaned.lowercase()
            return if (cleaned.isEmpty() || norm in HALLUCINATION_NOISE) "" else cleaned
        }

        private fun writeIntLE(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        fun transcribeWavWithGemini(
            apiKey: String,
            wavBytes: ByteArray,
            langPref: VoiceLanguagePref
        ): String? {
            val cleanKey = apiKey.trim()
            if (cleanKey.isEmpty() || wavBytes.size <= 44) return null
            val b64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
            val langHint = when (langPref) {
                VoiceLanguagePref.HI_IN -> "Hindi, Hinglish, or whatever language the user speaks"
                VoiceLanguagePref.EN_IN -> "English or whatever language the user speaks"
                VoiceLanguagePref.AUTO -> "the exact language spoken by the user (Nepali, Hindi, Hinglish, English, or any world language)"
            }

            val instruction =
                "Transcribe ONLY the clear human speech spoken directly to the assistant in $langHint. " +
                    "Output ONLY the raw spoken words with no quotes, no labels, and no commentary. " +
                    "If the audio is only background noise, breathing, coughs, TV bleed, or unintelligible sound, output NOTHING (empty string)."

            val payload = buildJsonObject {
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", instruction) })
                            add(buildJsonObject {
                                put("inlineData", buildJsonObject {
                                    put("mimeType", "audio/wav")
                                    put("data", b64Audio)
                                })
                            })
                        })
                    })
                })
                put("generationConfig", buildJsonObject {
                    put("temperature", 0.0)
                    put("maxOutputTokens", 140)
                })
            }.toString().toByteArray(StandardCharsets.UTF_8)

            for (model in ai.skydive.agent.brain.GeminiModelDiscovery.searchModels(cleanKey)) {
                var conn: HttpURLConnection? = null
                try {
                    val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 3_500
                        readTimeout = 7_500
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        setRequestProperty("x-goog-api-key", cleanKey)
                        setRequestProperty("Connection", "keep-alive")
                        setFixedLengthStreamingMode(payload.size)
                    }
                    conn.outputStream.use { it.write(payload) }
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        ai.skydive.agent.brain.GeminiModelDiscovery.httpError(code,model)
                        runCatching { conn.errorStream?.close() }
                        runCatching { conn.disconnect() }
                        if (code == 401 || code == 403) return null
                        continue
                    }
                    val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    val root = json.parseToJsonElement(body).jsonObject
                    val parts = root["candidates"]?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
                    val rawText = parts?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                    return sanitizeTranscript(rawText)
                } catch (_: Throwable) {
                    // Try next model in fallback chain
                } finally {
                    conn?.disconnect()
                }
            }
            return null
        }
    }

    // An old recorder may finish releasing after a rapid mute / unmute cycle.
    // Its cleanup must never stop the replacement capture thread.
    private val captureThread = AtomicReference<Thread?>(null)

    fun isRunning(): Boolean = captureThread.get() != null

    @SuppressLint("MissingPermission")
    fun start(
        isAssistantSpeaking: () -> Boolean,
        lastSpeechEndedAtMs: () -> Long,
        onBargeInDetected: (onsetTimestampMs: Long) -> Unit,
        onSpeechOnset: () -> Unit,
        onUtteranceWavCaptured: (wavBytes: ByteArray) -> Unit,
        onFallbackWakeNeeded: () -> Unit
    ): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return false
        if (isRunning()) return true

        val thread = Thread({
            var record: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            var agc: AutomaticGainControl? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) {
                    return@Thread
                }
                val candidateSources = intArrayOf(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MediaRecorder.AudioSource.MIC
                )
                var rec: AudioRecord? = null
                for (src in candidateSources) {
                    val attempt = runCatching {
                        AudioRecord(
                            src,
                            SAMPLE_RATE_HZ,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            max(minBuf * 3, FRAME_SAMPLES * 20)
                        )
                    }.getOrNull()
                    if (attempt != null && attempt.state == AudioRecord.STATE_INITIALIZED) {
                        rec = attempt
                        break
                    } else {
                        runCatching { attempt?.release() }
                    }
                }
                if (rec == null) {
                    return@Thread
                }
                record = rec
                val sid = rec.audioSessionId
                if (AcousticEchoCanceler.isAvailable()) {
                    aec = runCatching { AcousticEchoCanceler.create(sid)?.apply { enabled = true } }.getOrNull()
                }
                if (NoiseSuppressor.isAvailable()) {
                    ns = runCatching { NoiseSuppressor.create(sid)?.apply { enabled = true } }.getOrNull()
                }
                // Skip AutomaticGainControl to prevent ambient noise pumping / false triggers

                rec.startRecording()

                val vad = VadFrameAnalyzer(
                    requiredSpeechFrames = 2,    // 40ms snappy speech onset
                    requiredSilenceFrames = 11,  // 220ms ultra-fast end-of-turn
                    baseEnergyThreshold = 0.020f,
                    echoLeakGain = 0.055f
                )
                val frameBuf = ShortArray(FRAME_SAMPLES)
                val preRollRing = Array(PREROLL_FRAMES) { ShortArray(FRAME_SAMPLES) }
                var preRollWriteIdx = 0
                var preRollFilled = 0

                val utterancePcm = ByteArrayOutputStream(SAMPLE_RATE_HZ * 2 * 6)
                var capturingUtterance = false
                var capturedFrames = 0
                var lastRmsUiUpdateMs = 0L
                val evidence = SpeechEvidence()
                var echoCouplingRatio = 0.18f

                while (captureThread.get() === Thread.currentThread() && !Thread.currentThread().isInterrupted) {
                    val read = rec.read(frameBuf, 0, FRAME_SAMPLES)
                    if (captureThread.get() !== Thread.currentThread()) break
                    if (read < 0) {
                        McpState.setCaption("Microphone disconnected. Tap to restart.")
                        break
                    }
                    if (read == 0) continue
                    if (McpState.callMuted.value) {
                        capturingUtterance = false
                        capturedFrames = 0
                        evidence.clear()
                        preRollFilled = 0
                        preRollWriteIdx = 0
                        utterancePcm.reset()
                        vad.reset()
                        continue
                    }

                    val now = System.currentTimeMillis()
                    val assistantSpeaking = isAssistantSpeaking()
                    val withinTailCooldown = !assistantSpeaking && (now - lastSpeechEndedAtMs() < POST_TTS_TAIL_GUARD_MS)
                    val speakerAmp = if (assistantSpeaking) McpState.speakAmplitude.value else 0f

                    val decision = vad.processPcm16Frame(frameBuf, read, activeSpeakerAmplitude = speakerAmp)

                    if (!assistantSpeaking && now - lastRmsUiUpdateMs >= 45L) {
                        lastRmsUiUpdateMs = now
                        val db = if (decision.rms > 0.0001f) (20f * log10(decision.rms) + 45f).coerceIn(-2f, 12f) else -2f
                        McpState.setMicRmsDb(db)
                    }

                    if (withinTailCooldown && !capturingUtterance && !decision.isVoiceFrame) continue

                    if (assistantSpeaking && !capturingUtterance) {
                        // Mirror adaptive echo-coupling barge-in for Cartesia/Chat mode so users can
                        // interrupt mid-explanation naturally ("Tiger" -> "No, explain Leopard").
                        val spkRms = (speakerAmp * 0.45f).coerceIn(0f, 1f)
                        val bargeThreshold = minOf(0.16f, maxOf(0.038f, spkRms * echoCouplingRatio * 2.05f))
                        val isVocalBarge = decision.rms >= bargeThreshold && decision.zcr in 0.015f..0.44f
                        System.arraycopy(frameBuf, 0, preRollRing[preRollWriteIdx], 0, read)
                        if (read < FRAME_SAMPLES) preRollRing[preRollWriteIdx].fill(0, read)
                        preRollWriteIdx = (preRollWriteIdx + 1) % PREROLL_FRAMES
                        if (preRollFilled < PREROLL_FRAMES) preRollFilled++

                        if (evidence.accept(isVocalBarge, LaunchAudioProtection.suppressInterruption())) {
                            LaunchAudioProtection.confirmSpeech()
                            vad.beginConfirmedSpeech()
                            onBargeInDetected(now)
                            onSpeechOnset()
                            utterancePcm.reset()
                            val kept = minOf(preRollFilled, 10)
                            writePreRollToStream(preRollRing, preRollWriteIdx, kept, utterancePcm)
                            capturingUtterance = true
                            capturedFrames = kept
                            preRollFilled = 0
                        } else if (!isVocalBarge) {
                            if (spkRms > 0.04f && decision.rms < spkRms * 0.6f) {
                                val observed = (decision.rms / spkRms).coerceIn(0.06f, 0.55f)
                                echoCouplingRatio = echoCouplingRatio * 0.94f + observed * 0.06f
                            }
                        }
                        continue
                    }
                    evidence.clear()

                    // A key check may require a hardware Keystore operation. Avoid
                    // decrypting credentials for every 20 ms frame of room tone.
                    if (!capturingUtterance && decision.speechOnsetTriggered &&
                        (!JarvisSessionManager.isNetworkAvailable() || AgentPrefs.getEffectiveGeminiApiKey(context).isEmpty())
                    ) {
                        if (captureThread.compareAndSet(Thread.currentThread(), null)) onFallbackWakeNeeded()
                        break
                    }

                    if (!capturingUtterance) {
                        if (decision.speechOnsetTriggered) {
                            onSpeechOnset()
                            utterancePcm.reset()
                            writePreRollToStream(preRollRing, preRollWriteIdx, preRollFilled, utterancePcm)
                            appendShortsLE(frameBuf, read, utterancePcm)
                            capturingUtterance = true
                            capturedFrames = preRollFilled + 1
                        } else {
                            System.arraycopy(frameBuf, 0, preRollRing[preRollWriteIdx], 0, read)
                            if (read < FRAME_SAMPLES) preRollRing[preRollWriteIdx].fill(0, read)
                            preRollWriteIdx = (preRollWriteIdx + 1) % PREROLL_FRAMES
                            if (preRollFilled < PREROLL_FRAMES) preRollFilled++
                        }
                    } else {
                        appendShortsLE(frameBuf, read, utterancePcm)
                        capturedFrames++
                        if (decision.speechEndpointTriggered || capturedFrames >= MAX_UTTERANCE_FRAMES) {
                            val rawPcmBytes = utterancePcm.toByteArray()
                            val voiceFramesEstimate = capturedFrames - preRollFilled
                            capturingUtterance = false
                            capturedFrames = 0
                            preRollFilled = 0
                            utterancePcm.reset()
                            vad.reset()

                            if (voiceFramesEstimate >= MIN_UTTERANCE_FRAMES && rawPcmBytes.isNotEmpty()) {
                                onUtteranceWavCaptured(wrapRawPcmBytesAsWav(rawPcmBytes))
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                captureThread.compareAndSet(Thread.currentThread(), null)
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { agc?.release() }
                runCatching {
                    if (record?.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
                }
                runCatching { record?.release() }
            }
        }, "JarvisSilentAudioSession").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
        }
        if (captureThread.compareAndSet(null, thread)) thread.start()
        return true
    }

    fun stop() {
        captureThread.getAndSet(null)?.interrupt()
    }

    private fun writePreRollToStream(ring: Array<ShortArray>, writeIdx: Int, filled: Int, out: ByteArrayOutputStream) {
        if (filled <= 0) return
        val start = preRollStart(writeIdx, filled, ring.size)
        for (i in 0 until filled) {
            val frame = ring[(start + i) % ring.size]
            appendShortsLE(frame, frame.size, out)
        }
    }

    private fun appendShortsLE(samples: ShortArray, len: Int, out: ByteArrayOutputStream) {
        for (i in 0 until len) {
            val v = samples[i].toInt()
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
    }

    private fun wrapRawPcmBytesAsWav(pcmBytes: ByteArray): ByteArray {
        val pcmLen = pcmBytes.size - (pcmBytes.size % 2)
        val out = ByteArray(44 + pcmLen)
        val byteRate = SAMPLE_RATE_HZ * 2
        out[0] = 'R'.code.toByte(); out[1] = 'I'.code.toByte(); out[2] = 'F'.code.toByte(); out[3] = 'F'.code.toByte()
        writeIntLE(out, 4, 36 + pcmLen)
        out[8] = 'W'.code.toByte(); out[9] = 'A'.code.toByte(); out[10] = 'V'.code.toByte(); out[11] = 'E'.code.toByte()
        out[12] = 'f'.code.toByte(); out[13] = 'm'.code.toByte(); out[14] = 't'.code.toByte(); out[15] = ' '.code.toByte()
        writeIntLE(out, 16, 16)
        out[20] = 1; out[21] = 0
        out[22] = 1; out[23] = 0
        writeIntLE(out, 24, SAMPLE_RATE_HZ)
        writeIntLE(out, 28, byteRate)
        out[32] = 2; out[33] = 0
        out[34] = 16; out[35] = 0
        out[36] = 'd'.code.toByte(); out[37] = 'a'.code.toByte(); out[38] = 't'.code.toByte(); out[39] = 'a'.code.toByte()
        writeIntLE(out, 40, pcmLen)
        System.arraycopy(pcmBytes, 0, out, 44, pcmLen)
        return out
    }
}
