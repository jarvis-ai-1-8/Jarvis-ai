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
import androidx.core.content.ContextCompat
import ai.skydive.agent.service.McpState
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure real-time 16 kHz PCM Voice Activity & Barge-In Frame Analyzer.
 *
 * Uses adaptive Exponential Moving Average (EMA) background noise-floor tracking,
 * live TTS speaker playback amplitude echo-margin gating, and human-vocal Zero-Crossing Rate (ZCR)
 * filtering so background fans, keyboard clicks, and residual speaker bleed do NOT false-trigger,
 * while genuine human speech interrupts JARVIS in ~80–120 ms (4–6 frames @ 20 ms/frame).
 */
class VadFrameAnalyzer(
    private val requiredSpeechFrames: Int = 5, // 5 * 20ms = 100ms human speech onset
    private val requiredSilenceFrames: Int = 24, // 24 * 20ms = 480ms natural end-of-turn pause
    private val baseEnergyThreshold: Float = 0.024f,
    private val echoLeakGain: Float = 0.055f
) {
    var noiseFloorRms: Float = 0.008f
        private set

    var consecutiveSpeechFrames: Int = 0
        private set

    var consecutiveSilenceFrames: Int = 0
        private set

    var inSpeechSegment: Boolean = false
        private set

    data class FrameDecision(
        val rms: Float,
        val zcr: Float,
        val isVoiceFrame: Boolean,
        val speechOnsetTriggered: Boolean,
        val speechEndpointTriggered: Boolean
    )

    fun reset() {
        noiseFloorRms = 0.008f
        consecutiveSpeechFrames = 0
        consecutiveSilenceFrames = 0
        inSpeechSegment = false
    }

    fun beginConfirmedSpeech() {
        inSpeechSegment = true
        consecutiveSpeechFrames = requiredSpeechFrames
        consecutiveSilenceFrames = 0
    }

    fun processPcm16Frame(
        samples: ShortArray,
        length: Int = samples.size,
        activeSpeakerAmplitude: Float = 0f
    ): FrameDecision {
        if (length <= 0) {
            return FrameDecision(0f, 0f, isVoiceFrame = false, speechOnsetTriggered = false, speechEndpointTriggered = false)
        }
        var sumSq = 0.0
        var zeroCrossings = 0
        var prevSign = samples[0] >= 0
        for (i in 0 until length) {
            val s = samples[i].toInt()
            val norm = s / 32768.0
            sumSq += norm * norm
            val curSign = s >= 0
            if (curSign != prevSign && abs(s) > 160) {
                zeroCrossings++
                prevSign = curSign
            }
        }
        val rms = sqrt(sumSq / length).toFloat()
        val zcr = zeroCrossings.toFloat() / length.toFloat()

        // Dynamic threshold adapts to room ambient noise AND active TTS playback level
        val dynamicThreshold = maxOf(
            baseEnergyThreshold,
            noiseFloorRms * 2.8f + activeSpeakerAmplitude.coerceIn(0f, 1f) * echoLeakGain
        )
        // Human voiced + unvoiced speech @ 16kHz typically falls in ZCR 0.015..0.42
        val vocalZcr = zcr in 0.012f..0.44f
        val isVoice = rms >= dynamicThreshold && vocalZcr

        if (!isVoice && !inSpeechSegment) {
            // Smoothly adapt ambient noise floor during non-speech frames
            noiseFloorRms = (noiseFloorRms * 0.94f + rms * 0.06f).coerceIn(0.003f, 0.06f)
        }

        var onset = false
        var endpoint = false
        if (isVoice) {
            consecutiveSpeechFrames++
            consecutiveSilenceFrames = 0
            if (!inSpeechSegment && consecutiveSpeechFrames >= requiredSpeechFrames) {
                inSpeechSegment = true
                onset = true
            }
        } else {
            if (inSpeechSegment) {
                consecutiveSilenceFrames++
                if (consecutiveSilenceFrames >= requiredSilenceFrames) {
                    inSpeechSegment = false
                    consecutiveSpeechFrames = 0
                    endpoint = true
                }
            } else {
                consecutiveSpeechFrames = (consecutiveSpeechFrames - 1).coerceAtLeast(0)
            }
        }

        return FrameDecision(
            rms = rms,
            zcr = zcr,
            isVoiceFrame = isVoice,
            speechOnsetTriggered = onset,
            speechEndpointTriggered = endpoint
        )
    }
}

/**
 * Hardware-Accelerated Acoustic Echo Cancelled (AEC) Barge-In & Continuous VAD Monitor.
 *
 * Runs during JARVIS speech output (`SPEAKING`) using `AudioSource.VOICE_COMMUNICATION` +
 * Android hardware `AcousticEchoCanceler`, `NoiseSuppressor`, and `AutomaticGainControl`
 * so the user can naturally talk over JARVIS at any moment without tapping the screen.
 * The instant human speech onset is detected (~100 ms), it releases the mic hardware cleanly
 * and invokes `onUserBargeIn()` so TTS halts and speech recognition begins immediately.
 */
class BargeInVadEngine(
    private val context: Context
) {
    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SAMPLES = 320 // 20 ms @ 16 kHz
        private const val POST_START_SETTLE_MS = 60L
    }

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun startMonitoringDuringSpeech(onUserBargeIn: (onsetTimestampMs: Long) -> Unit) {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return
        if (!running.compareAndSet(false, true)) return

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
                    running.set(false)
                    return@Thread
                }
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf * 2, FRAME_SAMPLES * 8)
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    runCatching { rec.release() }
                    running.set(false)
                    return@Thread
                }
                record = rec
                val sessionId = rec.audioSessionId
                if (AcousticEchoCanceler.isAvailable()) {
                    aec = runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
                }
                if (NoiseSuppressor.isAvailable()) {
                    ns = runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
                }
                if (AutomaticGainControl.isAvailable()) {
                    agc = runCatching { AutomaticGainControl.create(sessionId)?.apply { enabled = true } }.getOrNull()
                }

                rec.startRecording()
                val analyzer = VadFrameAnalyzer(
                    requiredSpeechFrames = 4,
                    baseEnergyThreshold = if (aec?.enabled == true) 0.024f else 0.042f,
                    echoLeakGain = if (aec?.enabled == true) 0.05f else 0.11f
                )
                val frameBuf = ShortArray(FRAME_SAMPLES)
                val startedAt = System.currentTimeMillis()
                var triggered = false

                while (running.get() && !Thread.currentThread().isInterrupted) {
                    val read = rec.read(frameBuf, 0, FRAME_SAMPLES)
                    if (read <= 0) continue
                    val now = System.currentTimeMillis()
                    if (now - startedAt < POST_START_SETTLE_MS) continue

                    val speakerAmp = McpState.speakAmplitude.value
                    val decision = analyzer.processPcm16Frame(frameBuf, read, speakerAmp)
                    if (decision.speechOnsetTriggered) {
                        triggered = true
                        running.set(false)
                        break
                    }
                }

                // Release AudioRecord BEFORE invoking callback so SpeechRecognizer / Live WS can claim mic immediately!
                runCatching { rec.stop() }
                runCatching { aec?.release() }; aec = null
                runCatching { ns?.release() }; ns = null
                runCatching { agc?.release() }; agc = null
                runCatching { rec.release() }; record = null

                if (triggered) {
                    onUserBargeIn(System.currentTimeMillis())
                }
            } catch (_: Throwable) {
                running.set(false)
            } finally {
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { agc?.release() }
                runCatching { record?.stop() }
                runCatching { record?.release() }
                running.set(false)
            }
        }, "JarvisBargeInVad").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
        workerThread = thread
    }

    fun stopMonitoring() {
        if (!running.compareAndSet(true, false)) return
        workerThread?.interrupt()
        workerThread = null
    }

    fun isMonitoring(): Boolean = running.get()
}
