package ai.skydive.agent.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Full-Duplex Hardware-AEC Audio Engine for Gemini Live:
 * - Pairs `AudioManager.MODE_IN_COMMUNICATION` + `AudioTrack(USAGE_VOICE_COMMUNICATION)` +
 *   explicit `TYPE_BUILTIN_SPEAKER` communication device routing with
 *   `AudioRecord(VOICE_COMMUNICATION)` so Android silicon AEC cancels loudspeaker echo in hardware
 *   without dropping volume to the quiet earpiece.
 * - Disables acoustic RMS self-flush on built-in loudspeaker (eliminating mid-word syllable chops
 *   and phantom echo replies); Tap Orb / Barge-In stays 0 ms instant, and hands-free voice
 *   barge-in stays active automatically when a wired/Bluetooth/USB headset is attached.
 * - Blocking `LinkedBlockingQueue` on `THREAD_PRIORITY_AUDIO` + 80 ms jitter pre-buffer +
 *   3 ms soft fade-in + zero `LoudnessEnhancer` distortion.
 * - Fires `onPlaybackDrained()` ONLY after the FIFO queue empties AND hardware
 *   `AudioTrack.playbackHeadPosition` drains past the tail guard (eliminates early UI flicker).
 */
class JarvisLoudAudioEngine(
    context: Context,
    private val voiceBoostMillibels: Int = 0,
    private val bargeInRmsThreshold: Double = DEFAULT_BARGE_IN_RMS_THRESHOLD
) {
    companion object {
        const val DEFAULT_BARGE_IN_RMS_THRESHOLD = 4800.0
        const val DEFAULT_BARGE_IN_FRAMES = 6 // 6 * 20ms = 120ms real-time interruption
        const val ADAPTIVE_BARGE_IN_FLOOR_RMS = 1200.0
        const val ADAPTIVE_ECHO_MARGIN = 2.05
        const val ADAPTIVE_LOUDSPEAKER_MAX_RMS = 5600.0
        const val PLAYBACK_REVERB_TAIL_MS = 260L
        internal const val LOUDSPEAKER_TAIL_GUARD_MS = 260L
        private const val PREBUFFER_BYTES = 1_920
        private const val PREBUFFER_MAX_WAIT_MS = 35L
        private const val FADE_IN_SAMPLES = 72
        private const val FADE_OUT_SAMPLES = 48 // ~2ms @ 24kHz click-free fade-out
        private const val IDLE_KEEPALIVE_INTERVAL_MS = 20_000L
        private const val STARTUP_DISCARD_FRAMES = 2
        internal const val SPEECH_ONSET_FRAMES = 2
        internal const val HANGOVER_FRAMES = 14 // 14 * 20ms = 280ms ultra-snappy end-of-turn
        private const val UPLINK_BATCH_FRAMES = 1 // 20ms real-time uplink frames (zero batching lag)
        private const val PRE_ROLL_FRAMES = 10 // 10 * 20ms = 200ms pre-roll ring buffer

        private val WAKE_SENTINEL = ByteArray(0)
        private val DRAIN_SENTINEL = ByteArray(0)

        internal fun preRollStart(write: Int, filled: Int, capacity: Int): Int =
            (write - filled + capacity) % capacity


        /**
         * Adaptive AEC-aware real-time voice barge-in decision (works on BOTH built-in loudspeaker & headset):
         * - Rejects Jarvis's own residual speaker echo using the dynamically learned `echoCouplingRatio`
         * - Immediately admits clear human speech ("No, no, explain Leopard!") above `max(1650, spkRms * ratio * 2.35)`
         *   with vocal ZCR in 0.015..0.44 for 6 consecutive 20ms frames (120ms).
         */
        internal fun detectAdaptiveBargeIn(
            micRms: Double,
            micZcr: Float,
            speakerRms: Double,
            echoCouplingRatio: Double,
            externalHeadsetActive: Boolean,
            headsetFloorRms: Double = 1200.0
        ): Boolean {
            if (micZcr !in 0.015f..0.44f) return false
            val threshold = if (externalHeadsetActive) {
                minOf(DEFAULT_BARGE_IN_RMS_THRESHOLD, maxOf(headsetFloorRms, speakerRms * 0.08))
            } else {
                val safeRatio = echoCouplingRatio.coerceIn(0.06, 0.55)
                minOf(
                    ADAPTIVE_LOUDSPEAKER_MAX_RMS,
                    maxOf(ADAPTIVE_BARGE_IN_FLOOR_RMS, speakerRms * safeRatio * ADAPTIVE_ECHO_MARGIN)
                )
            }
            return micRms >= threshold
        }

        internal fun applySoftFadeOutPcm16(pcm: ByteArray, length: Int = pcm.size, rampSamples: Int = FADE_OUT_SAMPLES) {
            val totalSamples = (length / 2).coerceAtMost(pcm.size / 2)
            val count = minOf(totalSamples, rampSamples)
            if (count <= 1) return
            val startSample = totalSamples - count
            for (k in 0 until count) {
                val idx = (startSample + k) * 2
                val raw = ((pcm[idx + 1].toInt() shl 8) or (pcm[idx].toInt() and 0xFF)).toShort().toInt()
                val gain = (count - 1 - k).toFloat() / (count - 1).toFloat()
                val scaled = (raw * gain).toInt()
                pcm[idx] = (scaled and 0xFF).toByte()
                pcm[idx + 1] = ((scaled ushr 8) and 0xFF).toByte()
            }
        }

        internal fun speechThreshold(floor: Double) = maxOf(220.0, floor * 2.2).coerceAtMost(1300.0)

        // Only a successful PCM write may advance the deadline. A stalled DAC counter
        // must never push it into the future again when the microphone polls.
        internal fun playbackBusy(now: Long, end: Long, tail: Long, queued: Long) =
            queued > 0 || (end > 0 && now < end + tail)

        internal fun computeRemainingPlaybackMs(
            totalFramesWritten: Long,
            playbackHeadFrames: Long,
            queuedBytes: Long,
            trackBufferFrames: Long,
            sampleRate: Int = JarvisLiveAudioEngine.SPEAKER_SAMPLE_RATE
        ): Long {
            val safeWritten = totalFramesWritten.coerceAtLeast(0L)
            val safeHead = playbackHeadFrames.coerceAtLeast(0L)
            val inTrackFrames = if (safeHead in 1L..safeWritten) {
                (safeWritten - safeHead).coerceIn(0L, trackBufferFrames.coerceAtLeast(1L))
            } else {
                minOf(safeWritten, trackBufferFrames.coerceAtLeast(1L))
            }
            val queuedFrames = queuedBytes.coerceAtLeast(0L) / 2L
            return ((inTrackFrames + queuedFrames) * 1000L) / sampleRate.coerceAtLeast(8_000)
        }

        internal fun applySoftFadeInPcm16(pcm: ByteArray, length: Int = pcm.size, rampSamples: Int = FADE_IN_SAMPLES) {
            val totalSamples = (length / 2).coerceAtMost(pcm.size / 2)
            val count = minOf(totalSamples, rampSamples)
            if (count <= 1) return
            for (s in 0 until count) {
                val idx = s * 2
                val raw = ((pcm[idx + 1].toInt() shl 8) or (pcm[idx].toInt() and 0xFF)).toShort().toInt()
                val scaled = (raw * s) / count
                pcm[idx] = (scaled and 0xFF).toByte()
                pcm[idx + 1] = ((scaled ushr 8) and 0xFF).toByte()
            }
        }

        internal fun computePcm16RmsAndZcr(bytes: ByteArray, length: Int): Pair<Double, Float> {
            val samples = (length / 2).coerceAtMost(bytes.size / 2)
            if (samples <= 0) return 0.0 to 0f
            var sumSq = 0.0
            var zeroCrossings = 0
            var prevSign = (((bytes[1].toInt() shl 8) or (bytes[0].toInt() and 0xFF)).toShort().toInt()) >= 0
            for (s in 0 until samples) {
                val i = s * 2
                val sample = ((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xFF)).toShort().toInt()
                sumSq += sample.toDouble() * sample.toDouble()
                val curSign = sample >= 0
                if (curSign != prevSign && abs(sample) > 150) {
                    zeroCrossings++
                    prevSign = curSign
                }
            }
            return sqrt(sumSq / samples) to (zeroCrossings.toFloat() / samples.toFloat())
        }
    }

    private val appCtx = context.applicationContext
    private val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val trackLock = Any()
    private val oddByteLock = Any()
    private var micScope: CoroutineScope? = null
    private var audioTrack: AudioTrack? = null
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var focusRequest: AudioFocusRequest? = null
    private var micJob: Job? = null
    private var speakerThread: Thread? = null

    private val speakerQueue = LinkedBlockingQueue<ByteArray>()
    private val speakerRunning = AtomicBoolean(false)
    private val speakerFlushEpoch = AtomicLong(0L)
    private val queuedSpeakerBytes = AtomicLong(0L)
    private val totalFramesWritten = AtomicLong(0L)
    private val serverTurnCompletePendingDrain = AtomicBoolean(false)

    @Volatile private var trackBufferFrames: Long = 9_600L
    @Volatile private var playbackEndElapsedMs: Long = 0L
    @Volatile private var oddSpeakerByte: Int = -1
    @Volatile private var muted: Boolean = false
    private val muteGeneration = AtomicLong()
    @Volatile private var externalHeadsetActive: Boolean = false
    @Volatile private var lastMicAmpMs: Long = 0L
    @Volatile private var lastSpeakerAmpMs: Long = 0L
    @Volatile private var currentSpeakerRms: Double = 0.0
    @Volatile private var activeSpeakerRmsCb: ((Float) -> Unit)? = null
    @Volatile private var onPlaybackDrainedCb: (() -> Unit)? = null

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
        if (isMuted) muteGeneration.incrementAndGet()
    }

    fun startAudioPipeline(
        onBase64MicFrame: (String) -> Unit,
        onLocalBargeInDetected: () -> Unit,
        onMicRms: (Float) -> Unit = {},
        onSpeakerRms: (Float) -> Unit = {},
        onAudioStreamEnd: () -> Unit = {},
        onPlaybackDrained: () -> Unit = {}
    ) {
        stopAll()

        onPlaybackDrainedCb = onPlaybackDrained
        activeSpeakerRmsCb = onSpeakerRms
        serverTurnCompletePendingDrain.set(false)

        // True Android hardware AEC (MODE_IN_COMMUNICATION) routed explicitly to Loudspeaker unless headset attached
        externalHeadsetActive = detectExternalHeadset()
        runCatching { audioManager.mode = AudioManager.MODE_IN_COMMUNICATION }
        requestCommunicationAudioFocus()
        configureLoudspeakerOrHeadsetRouting()
        ensureAudibleVoiceVolume()

        micScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        initCommunicationSpeakerTrack()
        startSpeakerPlaybackThread()
        startProtectedMicCapture(
            onBase64MicFrame = onBase64MicFrame,
            onLocalBargeInDetected = onLocalBargeInDetected,
            onMicRms = onMicRms,
            onAudioStreamEnd = onAudioStreamEnd
        )
    }

    private fun detectExternalHeadset(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return false
        return outputs.any { dev ->
            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }

    private fun configureLoudspeakerOrHeadsetRouting() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = runCatching { audioManager.availableCommunicationDevices }.getOrNull().orEmpty()
            val target = if (externalHeadsetActive) {
                devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
            } else {
                devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            }
            if (target != null) {
                runCatching { audioManager.setCommunicationDevice(target) }
            }
        } else {
            @Suppress("DEPRECATION")
            runCatching { audioManager.isSpeakerphoneOn = !externalHeadsetActive }
        }
    }

    private fun ensureAudibleVoiceVolume() {
        runCatching {
            val stream = AudioManager.STREAM_VOICE_CALL
            val maxVol = audioManager.getStreamMaxVolume(stream)
            val curVol = audioManager.getStreamVolume(stream)
            if (!externalHeadsetActive && maxVol > 0 && curVol < maxVol * 0.65f) {
                audioManager.setStreamVolume(stream, (maxVol * 0.85f).toInt().coerceAtLeast(1), 0)
            }
        }
    }

    private fun requestCommunicationAudioFocus() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener { }
                .build()
            focusRequest = req
            runCatching { audioManager.requestAudioFocus(req) }
        }
    }

    private fun initCommunicationSpeakerTrack() {
        synchronized(trackLock) {
            oddSpeakerByte = -1
            totalFramesWritten.set(0L)
            playbackEndElapsedMs = 0L
            val sampleRate = JarvisLiveAudioEngine.SPEAKER_SAMPLE_RATE
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val bufferBytes = maxOf(minBuf * 4, 19_200)
            trackBufferFrames = (bufferBytes / 2L).coerceAtLeast(2400L)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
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
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { track.release() }
                return
            }

            if (!externalHeadsetActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching {
                    audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        ?.let { track.preferredDevice = it }
                }
            }
            runCatching { track.setVolume(AudioTrack.getMaxVolume()) }
            // Do NOT call track.play() until first pre-buffered audio arrives (eliminates startup underrun pops)
            audioTrack = track
        }
    }

    private fun startSpeakerPlaybackThread() {
        speakerRunning.set(true)
        speakerThread = Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
            var isTrackPlaying = false
            var needFadeIn = true
            var lastEpochSeen = speakerFlushEpoch.get()
            val batch = ArrayList<ByteArray>(6)

            while (speakerRunning.get()) {
                val dequeueEpoch = speakerFlushEpoch.get()
                val first = try {
                    if (serverTurnCompletePendingDrain.get()) {
                        speakerQueue.poll(35L, TimeUnit.MILLISECONDS)
                    } else {
                        speakerQueue.take()
                    }
                } catch (_: InterruptedException) {
                    if (!speakerRunning.get()) break
                    continue
                }
                if (!speakerRunning.get()) break

                if (first == null) {
                    val drained = synchronized(trackLock) {
                        if (!serverTurnCompletePendingDrain.get() || dequeueEpoch != speakerFlushEpoch.get() ||
                            speakerQueue.isNotEmpty() || isSpeakerPhysicallyPlaying()) return@synchronized false
                        val t = audioTrack
                        if (t != null && t.state == AudioTrack.STATE_INITIALIZED && isTrackPlaying) {
                            // The bounded drain above also covers devices whose head never advances.
                            // stop resets the native playback head, so reset the software baseline here too.
                            runCatching { t.stop(); t.flush() }
                        }
                        totalFramesWritten.set(0L)
                        playbackEndElapsedMs = 0L
                        serverTurnCompletePendingDrain.set(false)
                        isTrackPlaying = false
                        needFadeIn = true
                        currentSpeakerRms = 0.0
                        true
                    }
                    if (drained) {
                        activeSpeakerRmsCb?.invoke(0f)
                        onPlaybackDrainedCb?.invoke()
                    }
                    continue
                }

                if (first === WAKE_SENTINEL) {
                    // This worker exclusively owns playback. The next turn waits behind
                    // the fade without blocking input, the UI, or the WebSocket reader.
                    val track = synchronized(trackLock) { audioTrack }
                    if (track != null && isTrackPlaying) runCatching { VoiceDrain.interrupt(track) }
                    isTrackPlaying = false
                    needFadeIn = true
                    continue
                }
                // DRAIN_SENTINEL wakes take() WITHOUT resetting isTrackPlaying/needFadeIn so poll(35L) finishes draining cleanly
                if (first === DRAIN_SENTINEL || first.isEmpty()) {
                    continue
                }

                val myEpoch = speakerFlushEpoch.get()
                if (myEpoch != dequeueEpoch) continue // a flush always queues WAKE before new audio
                if (myEpoch != lastEpochSeen) {
                    lastEpochSeen = myEpoch
                    isTrackPlaying = false
                    needFadeIn = true
                }

                // 80 ms jitter pre-buffer when starting from silence prevents mid-word underrun skips
                batch.clear()
                batch.add(first)
                var batchBytes = first.size
                if (!isTrackPlaying && batchBytes < PREBUFFER_BYTES) {
                    val deadline = SystemClock.elapsedRealtime() + PREBUFFER_MAX_WAIT_MS
                    while (batchBytes < PREBUFFER_BYTES && speakerRunning.get() && speakerFlushEpoch.get() == myEpoch) {
                        val rem = deadline - SystemClock.elapsedRealtime()
                        if (rem <= 0L) break
                        val more = runCatching { speakerQueue.poll(rem, TimeUnit.MILLISECONDS) }.getOrNull() ?: break
                        if (more === WAKE_SENTINEL) {
                            val track = synchronized(trackLock) { audioTrack }
                            if (track != null && isTrackPlaying) runCatching { VoiceDrain.interrupt(track) }
                            isTrackPlaying = false
                            needFadeIn = true
                            break
                        }
                        if (more === DRAIN_SENTINEL || more.isEmpty()) break
                        batch.add(more)
                        batchBytes += more.size
                    }
                }

                if (needFadeIn && batch.isNotEmpty()) {
                    applySoftFadeInPcm16(batch[0], batch[0].size)
                    needFadeIn = false
                }

                for (chunk in batch) {
                    val size = chunk.size
                    try {
                        if (!speakerRunning.get() || speakerFlushEpoch.get() != myEpoch) break

                        val nowWall = SystemClock.elapsedRealtime()
                        val chunkRms = computePcm16Rms(chunk, size)
                        currentSpeakerRms = currentSpeakerRms * 0.45 + chunkRms * 0.55
                        if (nowWall - lastSpeakerAmpMs >= 40L) {
                            lastSpeakerAmpMs = nowWall
                            val rms = (chunkRms / 32768.0).toFloat()
                            activeSpeakerRmsCb?.invoke((rms * 3.6f).coerceIn(0f, 1f))
                        }

                        var offset = 0
                        var lastProgress = SystemClock.elapsedRealtime()
                        while (offset < size && speakerRunning.get() && speakerFlushEpoch.get() == myEpoch) {
                            // Serialize non-blocking writes and their counters with pause/flush.
                            val written = synchronized(trackLock) {
                                if (speakerFlushEpoch.get() != myEpoch) return@synchronized -1
                                val track = audioTrack ?: return@synchronized -1
                                if (track.state != AudioTrack.STATE_INITIALIZED) return@synchronized -1
                                runCatching {
                                    if (!isTrackPlaying) {
                                        track.play()
                                        isTrackPlaying = true
                                    }
                                    val n = track.write(chunk, offset, size - offset, AudioTrack.WRITE_NON_BLOCKING)
                                    if (n > 0) {
                                        val total = totalFramesWritten.addAndGet(n / 2L)
                                        val head = track.playbackHeadPosition.toLong() and 0xffffffffL
                                        val remaining = computeRemainingPlaybackMs(
                                            total, head, queuedSpeakerBytes.get() - offset - n, trackBufferFrames
                                        )
                                        playbackEndElapsedMs = SystemClock.elapsedRealtime() + remaining
                                    }
                                    n
                                }.getOrDefault(-1)
                            }
                            if (written > 0) {
                                offset += written
                                lastProgress = SystemClock.elapsedRealtime()
                            } else if (written == 0) {
                                // A dead route can reject every non-blocking write indefinitely.
                                if (SystemClock.elapsedRealtime() - lastProgress >= 1500L) {
                                    synchronized(trackLock) {
                                        if (speakerFlushEpoch.get() == myEpoch) {
                                            val pending = serverTurnCompletePendingDrain.get()
                                            flushSpeakerImmediately()
                                            if (pending) serverTurnCompletePendingDrain.set(true)
                                        }
                                    }
                                    break
                                }
                                runCatching { Thread.sleep(3L) }
                            } else {
                                break
                            }
                        }
                    } finally {
                        synchronized(trackLock) {
                            if (speakerFlushEpoch.get() == myEpoch) queuedSpeakerBytes.addAndGet(-size.toLong())
                        }
                    }
                }
            }
        }, "JarvisSpeakerAudio").apply {
            isDaemon = true
            start()
        }
    }

    fun writePcm24k(rawBytes: ByteArray, onSpeakerRms: (Float) -> Unit = {}) {
        val epoch = speakerFlushEpoch.get()
        if (rawBytes.isEmpty() || !speakerRunning.get()) return
        activeSpeakerRmsCb = onSpeakerRms
        serverTurnCompletePendingDrain.set(false)

        val evenChunk: ByteArray = synchronized(oddByteLock) {
            val merged = if (oddSpeakerByte >= 0) {
                ByteArray(rawBytes.size + 1).also {
                    it[0] = oddSpeakerByte.toByte()
                    System.arraycopy(rawBytes, 0, it, 1, rawBytes.size)
                }
            } else rawBytes
            val evenLen = if ((merged.size and 1) == 1) {
                oddSpeakerByte = merged[merged.size - 1].toInt() and 0xFF
                merged.size - 1
            } else {
                oddSpeakerByte = -1
                merged.size
            }
            if (evenLen <= 0) return
            if (evenLen == merged.size && merged !== rawBytes) merged else merged.copyOf(evenLen)
        }

        synchronized(trackLock) {
            if (!speakerRunning.get() || epoch != speakerFlushEpoch.get()) return
            queuedSpeakerBytes.addAndGet(evenChunk.size.toLong())
            speakerQueue.offer(evenChunk)
        }
    }

    fun flushSpeakerImmediately() {
        serverTurnCompletePendingDrain.set(false)
        currentSpeakerRms = 0.0
        synchronized(oddByteLock) { oddSpeakerByte = -1 }
        synchronized(trackLock) {
            speakerFlushEpoch.incrementAndGet()
            speakerQueue.clear()
            speakerQueue.offer(WAKE_SENTINEL)
            queuedSpeakerBytes.set(0L)
            totalFramesWritten.set(0L)
            playbackEndElapsedMs = 0L
        }
    }

    fun isSpeakerPhysicallyPlaying(): Boolean {
        val tailMs = if (externalHeadsetActive) PLAYBACK_REVERB_TAIL_MS else LOUDSPEAKER_TAIL_GUARD_MS
        return playbackBusy(SystemClock.elapsedRealtime(), playbackEndElapsedMs, tailMs, queuedSpeakerBytes.get())
    }

    /**
     * Called on Gemini Live `serverContent.turnComplete`. Defers notifying `onPlaybackDrained`
     * until the speaker FIFO queue and hardware AudioTrack actually finish playing.
     */
    fun markTurnPlaybackIdle() {
        synchronized(trackLock) {
            if (!speakerRunning.get()) return
            serverTurnCompletePendingDrain.set(true)
            speakerQueue.offer(DRAIN_SENTINEL)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startProtectedMicCapture(
        onBase64MicFrame: (String) -> Unit,
        onLocalBargeInDetected: () -> Unit,
        onMicRms: (Float) -> Unit,
        onAudioStreamEnd: () -> Unit
    ) {
        val sampleRate = JarvisLiveAudioEngine.MIC_SAMPLE_RATE
        val frameBytes = JarvisLiveAudioEngine.MIC_CHUNK_BYTES
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return

        // VOICE_COMMUNICATION pairs natively with USAGE_VOICE_COMMUNICATION AudioTrack for hardware silicon AEC
        val candidateSources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        var recorder: AudioRecord? = null
        for (src in candidateSources) {
            val attempt = runCatching {
                AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf * 3, frameBytes * 12)
                )
            }.getOrNull()
            if (attempt != null && attempt.state == AudioRecord.STATE_INITIALIZED) {
                recorder = attempt
                break
            } else {
                runCatching { attempt?.release() }
            }
        }
        val activeRecorder = recorder ?: return

        val sid = activeRecorder.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching { AcousticEchoCanceler.create(sid)?.apply { enabled = true } }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            ns = runCatching { NoiseSuppressor.create(sid)?.apply { enabled = true } }.getOrNull()
        }

        runCatching { activeRecorder.startRecording() }.onFailure {
            runCatching { activeRecorder.release() }
            return
        }
        audioRecord = activeRecorder
        val keepAliveSilenceB64 = Base64.encodeToString(ByteArray(frameBytes * 2), Base64.NO_WRAP)

        micJob = micScope?.launch {
            val buf = ByteArray(frameBytes)
            val batchBuf = ByteArray(frameBytes * UPLINK_BATCH_FRAMES)
            var batchFilled = 0

            val preRollSize = PRE_ROLL_FRAMES
            val preRoll = Array(preRollSize) { ByteArray(frameBytes) }
            var preRollWrite = 0
            var preRollCount = 0

            var seenMute = muteGeneration.get()
            var startupFramesLeft = STARTUP_DISCARD_FRAMES
            var noiseFloorRms = 90.0
            var echoCouplingRatio = if (externalHeadsetActive) 0.04 else 0.18
            var consecutiveVoiceFrames = 0
            var gateOpenFramesLeft = 0
            val evidence = SpeechEvidence()
            var lastUplinkAtMs = SystemClock.elapsedRealtime()

            fun flushUplinkBatch() {
                if (muted || seenMute != muteGeneration.get()) {
                    batchFilled = 0
                    return
                }
                if (batchFilled > 0) {
                    onBase64MicFrame(Base64.encodeToString(batchBuf, 0, batchFilled, Base64.NO_WRAP))
                    batchFilled = 0
                    lastUplinkAtMs = SystemClock.elapsedRealtime()
                }
            }

            fun enqueueSpeechFrame(src: ByteArray, len: Int) {
                if (batchFilled + len > batchBuf.size) flushUplinkBatch()
                System.arraycopy(src, 0, batchBuf, batchFilled, len)
                batchFilled += len
                if (batchFilled >= batchBuf.size) flushUplinkBatch()
            }

            while (isActive) {
                val read = runCatching { activeRecorder.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (read < 0 || !isActive) break
                if (read == 0) continue
                if (read < frameBytes) buf.fill(0, read, frameBytes)
                if (startupFramesLeft > 0) {
                    startupFramesLeft--
                    continue
                }

                if (muted || seenMute != muteGeneration.get()) {
                    // Discard a partially captured frame even for a mute/unmute between two reads.
                    // The transport owns the single end marker for a mute.
                    seenMute = muteGeneration.get()
                    batchFilled = 0
                    evidence.clear()
                    gateOpenFramesLeft = 0
                    consecutiveVoiceFrames = 0
                    preRollCount = 0
                    continue
                }

                val (rmsRaw, zcr) = computePcm16RmsAndZcr(buf, read)
                val now = System.currentTimeMillis()
                if (now - lastMicAmpMs >= 45L) {
                    lastMicAmpMs = now
                    val norm = ((rmsRaw / 32768.0) * 4.8).toFloat().coerceIn(0f, 1f)
                    onMicRms((norm * 14f - 2f).coerceIn(-2f, 10f))
                }

                val speakerActive = isSpeakerPhysicallyPlaying() || LiveFeedbackAcoustics.audible()
                val gateThreshold = speechThreshold(noiseFloorRms)
                val isVocalZcr = zcr in 0.015f..0.44f
                val isVoiceFrame = rmsRaw >= gateThreshold && isVocalZcr
                if (gateOpenFramesLeft == 0 && !speakerActive && !isVoiceFrame && rmsRaw < 850.0) {
                    noiseFloorRms = noiseFloorRms * 0.95 + rmsRaw * 0.05
                }

                if (speakerActive) {
                    if (gateOpenFramesLeft > 0) {
                        flushUplinkBatch()
                        gateOpenFramesLeft = 0
                    }
                    consecutiveVoiceFrames = 0
                    // Keep the 200ms pre-roll ring buffer live during playback so the opening syllable
                    // of a mid-speech interruption ("No, no, explain about Leopard") is NEVER clipped!
                    System.arraycopy(buf, 0, preRoll[preRollWrite], 0, minOf(read, frameBytes))
                    preRollWrite = (preRollWrite + 1) % preRollSize
                    if (preRollCount < preRollSize) preRollCount++

                    val spkRms = currentSpeakerRms
                    val isBargeFrame = detectAdaptiveBargeIn(
                        micRms = rmsRaw,
                        micZcr = zcr,
                        speakerRms = spkRms,
                        echoCouplingRatio = echoCouplingRatio,
                        externalHeadsetActive = externalHeadsetActive,
                        headsetFloorRms = minOf(bargeInRmsThreshold, 1200.0)
                    )
                    if (evidence.accept(isBargeFrame, LaunchAudioProtection.suppressInterruption())) {
                            LaunchAudioProtection.confirmSpeech()
                            flushSpeakerImmediately()
                            onLocalBargeInDetected()
                            // Immediately flush the full 200ms pre-roll into Gemini Live so zero words are lost
                            val start = preRollStart(preRollWrite, preRollCount, preRollSize)
                            for (i in 0 until preRollCount) {
                                enqueueSpeechFrame(preRoll[(start + i) % preRollSize], frameBytes)
                            }
                            preRollCount = 0
                            gateOpenFramesLeft = HANGOVER_FRAMES
                            flushUplinkBatch()
                    } else if (!isBargeFrame) {
                        // Dynamically learn the phone's live loudspeaker-to-mic residual echo ratio
                        if (!externalHeadsetActive && spkRms > 900.0 && rmsRaw < spkRms * 0.60) {
                            val observed = (rmsRaw / spkRms).coerceIn(0.06, 0.55)
                            echoCouplingRatio = echoCouplingRatio * 0.94 + observed * 0.06
                        }
                    }
                    continue
                }

                evidence.clear()

                if (gateOpenFramesLeft > 0) {
                    if (isVoiceFrame) gateOpenFramesLeft = HANGOVER_FRAMES else gateOpenFramesLeft--
                    enqueueSpeechFrame(buf, read)
                    if (gateOpenFramesLeft == 0) {
                        flushUplinkBatch()
                        onAudioStreamEnd()
                        lastUplinkAtMs = SystemClock.elapsedRealtime()
                    }
                } else if (isVoiceFrame) {
                    consecutiveVoiceFrames++
                    System.arraycopy(buf, 0, preRoll[preRollWrite], 0, minOf(read, frameBytes))
                    preRollWrite = (preRollWrite + 1) % preRollSize
                    if (preRollCount < preRollSize) preRollCount++

                    if (consecutiveVoiceFrames >= SPEECH_ONSET_FRAMES) {
                        val start = preRollStart(preRollWrite, preRollCount, preRollSize)
                        for (i in 0 until preRollCount) {
                            enqueueSpeechFrame(preRoll[(start + i) % preRollSize], frameBytes)
                        }
                        preRollCount = 0
                        consecutiveVoiceFrames = 0
                        gateOpenFramesLeft = HANGOVER_FRAMES
                    }
                } else {
                    consecutiveVoiceFrames = 0
                    System.arraycopy(buf, 0, preRoll[preRollWrite], 0, minOf(read, frameBytes))
                    preRollWrite = (preRollWrite + 1) % preRollSize
                    if (preRollCount < preRollSize) preRollCount++
                    val nowElapsed = SystemClock.elapsedRealtime()
                    if (nowElapsed - lastUplinkAtMs >= IDLE_KEEPALIVE_INTERVAL_MS) {
                        lastUplinkAtMs = nowElapsed
                        onBase64MicFrame(keepAliveSilenceB64)
                    }
                }
            }
        }
    }

    internal fun computePcm16Rms(bytes: ByteArray, length: Int): Double =
        computePcm16RmsAndZcr(bytes, length).first

    fun stopAll() {
        serverTurnCompletePendingDrain.set(false)
        onPlaybackDrainedCb = null
        micJob?.cancel(); micJob = null
        runCatching { micScope?.cancel() }; micScope = null

        speakerRunning.set(false)
        speakerFlushEpoch.incrementAndGet()
        speakerQueue.clear()
        speakerQueue.offer(WAKE_SENTINEL)
        queuedSpeakerBytes.set(0L)
        totalFramesWritten.set(0L)
        speakerThread?.interrupt()
        runCatching { speakerThread?.join(150L) }
        speakerThread = null
        currentSpeakerRms = 0.0
        activeSpeakerRmsCb = null
        playbackEndElapsedMs = 0L

        runCatching { aec?.release() }; aec = null
        runCatching { ns?.release() }; ns = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }; audioRecord = null

        synchronized(oddByteLock) { oddSpeakerByte = -1 }
        synchronized(trackLock) {
            runCatching { audioTrack?.stop() }
            runCatching { audioTrack?.release() }; audioTrack = null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            runCatching { audioManager.isSpeakerphoneOn = false }
        }
        runCatching { audioManager.mode = AudioManager.MODE_NORMAL }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { req -> runCatching { audioManager.abandonAudioFocusRequest(req) } }
        }
        focusRequest = null
    }

    fun release() {
        stopAll()
    }
}
