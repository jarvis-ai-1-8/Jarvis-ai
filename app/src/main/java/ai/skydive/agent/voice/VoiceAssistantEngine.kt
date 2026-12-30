package ai.skydive.agent.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.brain.HybridJarvisBrain
import ai.skydive.agent.brain.JarvisCommandRouter
import ai.skydive.agent.brain.JarvisContextMemory
import ai.skydive.agent.brain.RichExplanationHub
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.service.McpService
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.VoiceOrbState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class NeuralTtsConfig(
    val providerName: String = "android-hd",
    val endpointUrl: String? = null,
    val voiceId: String? = null,
    val preferredLanguageTag: String = "en-IN",
    val speechRate: Float = 0.96f,
    val pitch: Float = 1.02f
)

interface TtsProvider {
    fun speak(
        text: String,
        languageTag: String,
        onStart: () -> Unit = {},
        onDone: () -> Unit = {},
        preferInstantLocal: Boolean = false
    )
    fun stop()
    fun isSpeaking(): Boolean
    fun isReady(): Boolean = false
    fun release()
}

class AndroidTtsProvider(
    private val context: Context,
    private val config: NeuralTtsConfig = NeuralTtsConfig(),
    private val playbackAllowed: () -> Boolean = cloudVoices::allowsLocal
) : TtsProvider {

    companion object {
        private val SENTENCE_SPLIT_REGEX = Regex("(?<=[.!?।\\n])\\s+")
        private const val DEFAULT_MAX_CHUNK_CHARS = 360
        private const val FAST_FIRST_CHUNK_CHARS = 140

        internal fun humanizeTextForSpeech(text: String): String =
            collapseStutteredWords(
                ai.skydive.agent.core.MemoryStore.stripMemoryBlocks(text)
                    .replace(Regex("```[\\s\\S]*?```"), " ")
                    .replace(Regex("https?://\\S+"), " ")
                    .replace(Regex("[\\u2192\\u27A1]+|->"), ", ")
                    .replace(Regex("(?m)^\\s*[-•*]+\\s+"), "")
                    .replace(Regex("[*_`~#>\\[\\]]+"), "")
                    .replace(Regex("\\s*\\|\\s*"), ", ")
                    .replace(Regex("\\s*[—–]+\\s*"), ", ")
                    .replace(Regex(";\\s*"), ", ")
                    .replace(Regex("(?i)\\be\\.g\\.\\s*"), "for example ")
                    .replace(Regex("(?i)\\bi\\.e\\.\\s*"), "that is ")
                    .replace(Regex("(?i)\\betc\\."), "etcetera")
                    .replace(Regex("(?i)\\bvs\\.?\\b"), "versus")
                    .replace(Regex("(?i)\\bw/\\s*"), "with ")
                    .replace(Regex("\\s+&\\s+"), " and ")
                    .replace(Regex("[\\p{So}\\p{Cn}]+"), " ")
                    .replace(Regex("\\n+"), ". ")
                    .replace(Regex("\\.{2,}"), ".")
                    .replace(Regex(",\\s*,"), ",")
                    .replace(Regex("\\s+([,.!?।])"), "$1")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            )

        internal fun stripMarkdownForSpeech(text: String): String = humanizeTextForSpeech(text)

        internal fun collapseStutteredWords(text: String): String {
            val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.size <= 1) return text.trim()
            val dedup = ArrayList<String>(words.size)
            val punctChars = charArrayOf(',', '.', '!', '?', '।')
            for (w in words) {
                val prev = dedup.lastOrNull()
                val prevCore = prev?.trim(*punctChars)
                val curCore = w.trim(*punctChars)
                val isMusicalSyllable = curCore.length <= 3 && curCore.lowercase(Locale.US) in setOf("la", "na", "da", "sha", "ba", "cha", "ha", "ooh", "hey", "bye")
                if (prev != null && !prevCore.isNullOrEmpty() && !isMusicalSyllable && prevCore.equals(curCore, ignoreCase = true)) {
                    var merged = if (curCore.first().isUpperCase() && prevCore.first().isLowerCase()) curCore + prev.drop(prevCore.length) else prev
                    if (w.last() in punctChars && merged.last() !in punctChars) {
                        merged += w.last()
                    }
                    dedup[dedup.lastIndex] = merged
                    continue
                }
                dedup.add(w)
            }
            val cleaned = ArrayList<String>(dedup.size)
            var i = 0
            while (i < dedup.size) {
                var skipped = false
                for (span in 3 downTo 2) {
                    if (i + span * 2 <= dedup.size) {
                        val matches = (0 until span).all { k ->
                            dedup[i + k].equals(dedup[i + span + k], ignoreCase = true)
                        }
                        if (matches) {
                            for (k in 0 until span) cleaned.add(dedup[i + k])
                            i += span * 2
                            skipped = true
                            break
                        }
                    }
                }
                if (!skipped) {
                    cleaned.add(dedup[i])
                    i++
                }
            }
            return cleaned.joinToString(" ")
        }

        internal fun splitIntoSpeakableChunks(
            text: String,
            maxChunkChars: Int = DEFAULT_MAX_CHUNK_CHARS
        ): List<String> {
            val cleaned = stripMarkdownForSpeech(text)
            if (cleaned.isEmpty()) return emptyList()
            val safeCap = maxChunkChars.coerceAtLeast(1)
            if (cleaned.length <= safeCap) return listOf(cleaned)
            val rawSentences = cleaned.split(SENTENCE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
            if (rawSentences.isEmpty()) return listOf(cleaned)

            val chunks = ArrayList<String>()
            val current = StringBuilder()
            val firstLimit = minOf(safeCap, FAST_FIRST_CHUNK_CHARS)
            for (sentence in rawSentences) {
                val activeLimit = if (chunks.isEmpty()) firstLimit else safeCap
                if (current.isEmpty()) {
                    current.append(sentence)
                } else if (current.length + 1 + sentence.length <= activeLimit) {
                    current.append(' ').append(sentence)
                } else {
                    chunks.add(current.toString())
                    current.clear()
                    current.append(sentence)
                }
            }
            if (current.isNotEmpty()) chunks.add(current.toString())
            return chunks.filter { it.isNotEmpty() }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ready = AtomicBoolean(false)
    private val speaking = AtomicBoolean(false)
    @Volatile private var tts: TextToSpeech? = null

    @Volatile private var activeBatchPrefix: String? = null
    @Volatile private var activeFirstUtteranceId: String? = null
    @Volatile private var activeFinalUtteranceId: String? = null
    @Volatile private var currentOnStart: (() -> Unit)? = null
    @Volatile private var currentOnDone: (() -> Unit)? = null

    private data class PendingSpeech(
        val text: String,
        val languageTag: String,
        val onStart: () -> Unit,
        val onDone: () -> Unit,
        val preferInstantLocal: Boolean
    )

    @Volatile private var pendingSpeech: PendingSpeech? = null
    @Volatile private var lastText: String = ""
    @Volatile private var lastLanguageTag: String = "en-IN"
    @Volatile private var lastRetriedOffline: Boolean = false

    private val cachedVoices = java.util.concurrent.ConcurrentHashMap<String, Voice>()

    private var ttsGeneration = 0L

    private fun initializeForLocalSpeech() {
        if (tts != null || !playbackAllowed()) return
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ready.set(true)
                tts?.setSpeechRate(config.speechRate.coerceIn(0.8f, 1.35f))
                tts?.setPitch(config.pitch.coerceIn(0.85f, 1.2f))
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        speaking.set(true)
                        if (utteranceId == activeFirstUtteranceId) {
                            mainHandler.post { if (utteranceId == activeFirstUtteranceId) currentOnStart?.invoke() }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != null && utteranceId == activeFinalUtteranceId) {
                            speaking.set(false)
                            mainHandler.post { if (utteranceId == activeFinalUtteranceId) currentOnDone?.invoke() }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        handleTtsError(utteranceId)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        handleTtsError(utteranceId)
                    }
                })
                pendingSpeech?.let { pending ->
                    pendingSpeech = null
                    val generation = ttsGeneration
                    mainHandler.post {
                        if (generation == ttsGeneration && playbackAllowed()) {
                            speak(pending.text, pending.languageTag, pending.onStart, pending.onDone, pending.preferInstantLocal)
                        }
                    }
                }
            } else {
                val pending = pendingSpeech
                pendingSpeech = null
                runCatching { tts?.shutdown() }
                tts = null
                if (pending != null) mainHandler.post { pending.onDone() }
            }
        }
    }

    private fun handleTtsError(utteranceId: String?) {
        val prefix = activeBatchPrefix
        val matchesActive = utteranceId == null || utteranceId == activeFinalUtteranceId ||
            (prefix != null && utteranceId.startsWith(prefix))
        if (!matchesActive || prefix == null || !playbackAllowed()) return
        val engine = tts
        if (!lastRetriedOffline && engine != null && lastText.isNotBlank()) {
            lastRetriedOffline = true
            mainHandler.post {
                if (activeBatchPrefix != prefix || !playbackAllowed()) return@post
                selectBestNaturalVoice(engine, lastLanguageTag, forceOffline = true)
                val retryId = "skydive_offline_${UUID.randomUUID()}"
                activeBatchPrefix = retryId
                activeFirstUtteranceId = retryId
                activeFinalUtteranceId = retryId
                speaking.set(true)
                val ok = runCatching {
                    engine.speak(lastText, TextToSpeech.QUEUE_FLUSH, null, retryId)
                }.getOrDefault(TextToSpeech.ERROR)
                if (ok == TextToSpeech.ERROR) {
                    speaking.set(false)
                    currentOnDone?.invoke()
                }
            }
            return
        }
        speaking.set(false)
        mainHandler.post { currentOnDone?.invoke() }
    }

    override fun speak(
        text: String,
        languageTag: String,
        onStart: () -> Unit,
        onDone: () -> Unit,
        preferInstantLocal: Boolean
    ) {
        if (!playbackAllowed()) {
            mainHandler.post { onDone() }
            return
        }
        val engine = tts
        val chunks = splitIntoSpeakableChunks(text)
        if (chunks.isEmpty()) {
            mainHandler.post { onDone() }
            return
        }
        if (!ready.get() || engine == null) {
            pendingSpeech = PendingSpeech(text, languageTag, onStart, onDone, preferInstantLocal)
            initializeForLocalSpeech()
            return
        }

        pendingSpeech = null
        lastText = text
        lastLanguageTag = languageTag
        lastRetriedOffline = preferInstantLocal
        currentOnStart = onStart
        currentOnDone = onDone
        selectBestNaturalVoice(engine, languageTag, forceOffline = preferInstantLocal)
        val rate = if (SmartLocalBrain.containsDevanagari(text)) 0.93f else config.speechRate
        val expression = ai.skydive.agent.core.SpeechExpression.update(text)
        engine.setSpeechRate((rate * expression.pace).coerceIn(0.8f, 1.25f))
        engine.setPitch((config.pitch * expression.pitch).coerceIn(0.9f, 1.12f))

        val batchId = UUID.randomUUID().toString()
        val prefix = "skydive_${batchId}_"
        val firstId = "${prefix}0"
        val lastId = "${prefix}${chunks.lastIndex}"
        activeBatchPrefix = prefix
        activeFirstUtteranceId = firstId
        activeFinalUtteranceId = lastId
        speaking.set(true)

        var anyQueued = false
        chunks.forEachIndexed { index, chunk ->
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uid = "${prefix}$index"
            val rc = runCatching { engine.speak(chunk, mode, null, uid) }.getOrDefault(TextToSpeech.ERROR)
            if (rc != TextToSpeech.ERROR) {
                anyQueued = true
            }
        }
        if (!anyQueued) {
            speaking.set(false)
            activeBatchPrefix = null
            activeFirstUtteranceId = null
            activeFinalUtteranceId = null
            mainHandler.post { onDone() }
        }
    }

    override fun stop() {
        ttsGeneration++
        currentOnStart = null
        currentOnDone = null
        pendingSpeech = null
        speaking.set(false)
        activeBatchPrefix = null
        activeFirstUtteranceId = null
        activeFinalUtteranceId = null
        runCatching { tts?.stop() }
    }

    override fun isSpeaking(): Boolean = speaking.get()

    override fun isReady(): Boolean = ready.get()

    override fun release() {
        stop()
        pendingSpeech = null
        speaking.set(false)
        ready.set(false)
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    private fun selectBestNaturalVoice(engine: TextToSpeech, languageTag: String, forceOffline: Boolean = false) {
        val cacheKey = "$languageTag|$forceOffline|${isOnline()}"
        cachedVoices[cacheKey]?.let { cached ->
            if (runCatching { engine.voice = cached }.isSuccess) return
            cachedVoices.remove(cacheKey)
        }
        val targetLocale = Locale.forLanguageTag(languageTag)
        val online = !forceOffline && isOnline()
        val voices = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())

        val candidates = voices.filter { v ->
            val locale = v.locale ?: return@filter false
            val langMatches = locale.language.equals(targetLocale.language, ignoreCase = true)
            val usable = if (forceOffline) !v.isNetworkConnectionRequired else (!v.isNetworkConnectionRequired || online)
            val installed = v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
            langMatches && usable && installed
        }

        val bestVoice = candidates.maxByOrNull { scoreVoice(it, targetLocale, online) }
        if (bestVoice != null) {
            val applied = runCatching { engine.voice = bestVoice }.isSuccess
            if (applied) {
                cachedVoices[cacheKey] = bestVoice
                return
            }
        }

        val avail = runCatching { engine.isLanguageAvailable(targetLocale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (avail >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = targetLocale
        } else {
            val indianEn = Locale.forLanguageTag("en-IN")
            val enInAvail = runCatching { engine.isLanguageAvailable(indianEn) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            engine.language = if (enInAvail >= TextToSpeech.LANG_AVAILABLE) indianEn else Locale.US
        }
    }

    private fun scoreVoice(voice: Voice, targetLocale: Locale, online: Boolean): Int {
        var score = 0
        val locale = voice.locale
        val nameLower = voice.name.lowercase(Locale.US)
        if (locale != null && locale.country.equals(targetLocale.country, ignoreCase = true)) {
            score += 45
        }
        if (voice.quality >= Voice.QUALITY_VERY_HIGH) {
            score += 70
        } else if (voice.quality >= Voice.QUALITY_HIGH) {
            score += 50
        } else if (voice.quality >= Voice.QUALITY_NORMAL) {
            score += 18
        }
        val looksNeural = nameLower.contains("neural") ||
            nameLower.contains("wavenet") ||
            nameLower.contains("studio") ||
            nameLower.contains("enhanced") ||
            nameLower.contains("-network")
        if (voice.isNetworkConnectionRequired) {
            score += if (online) (if (looksNeural) 65 else 35) else -500
        } else {
            score += if (looksNeural) 55 else 20
        }
        if (nameLower.contains("espeak") || nameLower.contains("pico")) {
            score -= 200
        }
        if (voice.latency <= Voice.LATENCY_NORMAL) {
            score += 15
        }
        return score
    }

    private fun isOnline(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val active = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)
}

/**
 * Persistent Real-Time Conversational Voice Engine for JARVIS.
 *
 * Production Hardening Highlights:
 * - **Application-Scoped Retained Singleton (`getOrCreate`)**: Survives screen rotations,
 *   backgrounding, and `MainActivity` recreation when JARVIS launches YouTube, Chrome, or Settings.
 * - **Persistent Session**: Pressing START JARVIS once keeps the microphone session active across
 *   unlimited consecutive turns and 30+ second silences until the user explicitly presses STOP.
 * - **Acoustic Voice Barge-In (`BargeInVadEngine`)**: Monitors AEC-cleaned 16 kHz microphone audio
 *   while JARVIS is speaking, interrupting TTS and in-flight AI generation within `<120 ms`.
 * - **7s `onEndOfSpeech` Watchdog & Capped Busy Backoff**: Prevents OEM `SpeechRecognizer` stalls
 *   from ever freezing JARVIS on `"Processing…"`.
 * - **Headset-Aware & Imperative-Safe Self-Echo Filter (`1450 ms`)**: Never suppresses real user
 *   commands on headphones/Bluetooth or short imperatives (`"Open..."`, `"Play..."`).
 */
class VoiceAssistantEngine(
    context: Context,
    private val backend: PhoneAgentBackend,
    private val ttsProvider: TtsProvider = AndroidTtsProvider(context.applicationContext)
) {

    private val appContext: Context = context.applicationContext

    companion object {
        private const val RETRY_BUSY_BACKOFF_MS = 450L
        private const val RETRY_IDLE_BACKOFF_MS = 80L
        private const val POST_TTS_MIC_RESUME_MS = 80L
        private const val DUPLICATE_UTTERANCE_WINDOW_MS = 2_400L
        private const val SELF_ECHO_WINDOW_MS = 1_450L
        private const val END_OF_SPEECH_WATCHDOG_MS = 7_000L
        private const val PENDING_REPLY_NOTICE_MS = 8_000L
        private const val REPLY_TIMEOUT_RECOVERY_MS = 24_000L

        private val END_SESSION_PHRASES = setOf(
            "end call", "hang up", "cut the call", "drop the call", "disconnect call",
            "stop jarvis", "shutdown jarvis", "shut down jarvis", "exit jarvis",
            "bye jarvis", "goodbye jarvis", "good bye jarvis", "call band karo",
            "jarvis-ai band karo", "jarvis ai band karo", "jarvis band karo", "skydive band karo", "deep dive band karo", "deepdive band karo", "phone rakho", "कॉल बंद करो", "अलविदा"
        )

        private val IMPERATIVE_PREFIXES = listOf(
            "open ", "launch ", "start ", "play ", "search ", "find ", "scroll ",
            "tap ", "click ", "go back", "go home", "stop", "pause", "resume",
            "volume ", "brightness ", "mute", "unmute"
        )

        fun getShared(context: Context): Pair<PhoneAgentBackend, VoiceAssistantEngine> {
            val appCtx = context.applicationContext
            val skydiveApp = appCtx as? ai.skydive.agent.SkydiveApplication
                ?: error("SkydiveApplication must be registered in AndroidManifest.xml")
            return skydiveApp.getOrCreateSharedVoice()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private val listening = AtomicBoolean(false)
    private val continuousMode = AtomicBoolean(false)
    private val lastTurnWasVoice = AtomicBoolean(false)
    private val actionInFlight = AtomicBoolean(false)
    private var consecutiveErrorCount = 0
    private var languageFallbackTag: String? = null

    @Volatile private var lastPartialTranscript: String = ""
    @Volatile private var lastDispatchedNorm: String = ""
    @Volatile private var lastDispatchedAtMs: Long = 0L
    @Volatile private var lastSpokenText: String = ""
    @Volatile private var lastSpokenNorm: String = ""
    @Volatile private var lastSpokenQueuedAtMs: Long = 0L
    @Volatile private var lastSpokenEndedAtMs: Long = 0L

    private var pendingRetry: Runnable? = null
    private var pendingNoticeRunnable: Runnable? = null
    private var pendingTimeoutRunnable: Runnable? = null
    private var endOfSpeechWatchdogRunnable: Runnable? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val voicePipeline = NaturalVoicePipeline(appContext, ttsProvider)
    private val bargeInVad = BargeInVadEngine(appContext)
    private val silentSession = SilentContinuousAudioSession(appContext)
    private val liveAudioEngine = JarvisLiveAudioEngine(appContext, backend)
    @Volatile private var preferredGeminiLive = false
    private val liveAudioActive = AtomicBoolean(false)
    private val pendingSpeakQueue = ArrayDeque<Pair<String, Boolean>>()
    private val speakHookRef: (String) -> Unit = { text -> speak(text) }
    private val speakFastHookRef: (String) -> Unit = { text -> speak(text, fastLocal = true) }
    private val stopSpeechHookRef: () -> Unit = { bargeIn() }
    private val toggleOverlayVoiceHookRef: () -> Unit = { toggleListening() }

    init {
        McpState.registerSpeakHook(speakHookRef) { voicePipeline.isReady() }
        McpState.registerFastSpeakHook(speakFastHookRef)
        McpState.registerStopSpeechHook(stopSpeechHookRef)
        McpState.registerOverlayVoiceToggleHook(toggleOverlayVoiceHookRef)
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    fun isContinuousSessionActive(): Boolean = continuousMode.get() && JarvisSessionManager.isSessionActive()

    fun isAudioReleased(): Boolean =
        !listening.get() && !voicePipeline.isSpeaking() && !bargeInVad.isMonitoring() && audioFocusRequest == null

    fun resetLanguageFallback() {
        languageFallbackTag = null
    }

    /**
     * Seamlessly updates recognition locale without terminating an active live voice call!
     */
    fun onVoiceLanguageChanged() {
        runOnMain {
            languageFallbackTag = null
            if (isContinuousSessionActive() || McpState.isInLiveCall.value) {
                if (!McpState.callMuted.value && !voicePipeline.isSpeaking()) {
                    listening.set(false)
                    runCatching { recognizer?.cancel() }
                    startListening()
                }
            } else {
                stopListening()
            }
        }
    }

    private fun warmListeningPrompt(): String {
        val name = AgentPrefs.getUserName(appContext).trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        return if (name.isNotEmpty()) "Listening, $name…" else "Listening…"
    }

    private fun warmIdlePrompt(): String {
        val name = AgentPrefs.getUserName(appContext).trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        return if (name.isNotEmpty()) "Ready whenever you are, $name" else "Ready whenever you are"
    }

    private fun playWakeCue() {
        // Intentionally silent (v3.6 Zero-Beep policy: no ToneGenerator beeps ever)
    }

    private fun requestAssistantAudioFocus() {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (audioFocusRequest == null) {
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAcceptsDelayedFocusGain(true)
                        .setOnAudioFocusChangeListener { /* Keep continuous session resilient */ }
                        .build()
                    audioFocusRequest = req
                    am.requestAudioFocus(req)
                }
            }
        }
    }

    private fun abandonAssistantAudioFocus() {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val req = audioFocusRequest
            audioFocusRequest = null
            if (am != null && req != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                am.abandonAudioFocusRequest(req)
            }
        }
    }

    private fun liveCallGreeting(): String {
        val name = AgentPrefs.getUserName(appContext).trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        val hindi = McpState.voiceLanguage.value == ai.skydive.agent.core.VoiceLanguagePref.HI_IN
        return when {
            hindi && name.isNotEmpty() -> "नमस्ते $name, मैं तैयार हूँ। क्या करना है?"
            hindi -> "नमस्ते, मैं सुन रहा हूँ। बताइए क्या करना है?"
            name.isNotEmpty() -> "Hey $name! I'm here. What are we working on?"
            else -> "Hey! I'm here. What are we working on?"
        }
    }

    /**
     * Starts a persistent, real-time JARVIS voice session ONCE (`START JARVIS`).
     * Continues listening, executing tasks, speaking, and handling acoustic barge-in
     * indefinitely until `endLiveCall()` / `stopListening()` (`STOP`) is invoked.
     */
    private fun switchToOfflineVoice() {
        if (!continuousMode.get() || ai.skydive.agent.core.JarvisPolicy.sleeping) return
        val voicePref = AgentPrefs.getActiveVoiceProvider(appContext)
        val hasCloudVoice = AgentPrefs.hasCartesiaConfigured(appContext) ||
            (AgentPrefs.getEffectiveGeminiApiKey(appContext).isNotEmpty() && voicePref != "offline" && voicePref != "local_tts")
        if (hasCloudVoice && (preferredGeminiLive || voicePref in setOf("cartesia", "gemini", "auto"))) {
            // Brief WiFi/5G flicker must NEVER kill a cloud/Live voice session or start robotic local TTS!
            McpState.setLiveModeLabel("Reconnecting voice…")
            McpState.setCaption("Network blinked — waiting to resume Live voice…")
            return
        }
        ai.skydive.agent.brain.OnDeviceLiteRtBrain.prepareOffline(appContext)
        if (liveAudioActive.getAndSet(false)) liveAudioEngine.stopSession()
        silentSession.stop()
        resetRecognizer()
        listening.set(false)
        McpState.setLiveModeLabel("Offline · On device")
        if (!McpState.callMuted.value && !actionInFlight.get() && !voicePipeline.isSpeaking()) startListening()
    }

    private fun startGeminiLiveWithRecovery(geminiKey: String, legacyRec: SpeechRecognizer?) {
        preferredGeminiLive = true
        synchronized(pendingSpeakQueue) { pendingSpeakQueue.clear() }
        voicePipeline.stopAll()
        ttsProvider.stop()
        liveAudioActive.set(true)
        McpState.setLiveModeLabel("Gemini Live · ${AgentPrefs.getGeminiVoiceName(appContext)}")
        liveAudioEngine.startSession(
            geminiApiKey = geminiKey,
            voiceMode = LiveVoiceMode.GEMINI_NATIVE_AUDIO,
            geminiVoiceName = AgentPrefs.getGeminiVoiceName(appContext),
            legacyRecognizerToKill = legacyRec,
            onFallback = { reason ->
                runOnMain {
                    liveAudioActive.set(false)
                    McpState.setLiveModeLabel("")
                    if (!continuousMode.get() || !McpState.isInLiveCall.value) return@runOnMain
                    val permanentAuthErr = reason.contains("Missing Gemini", ignoreCase = true) ||
                        reason.contains("permission", ignoreCase = true) ||
                        reason.contains("HTTP 401", ignoreCase = true) ||
                        reason.contains("HTTP 403", ignoreCase = true)
                    if (!permanentAuthErr && preferredGeminiLive && !McpState.callMuted.value) {
                        McpState.appendLog("Gemini Live interrupted ($reason) — scheduling auto-retry")
                        McpState.setCaption("Reconnecting Gemini Live…")
                        mainHandler.postDelayed({
                            if (continuousMode.get() && McpState.isInLiveCall.value && preferredGeminiLive &&
                                !liveAudioActive.get() && !McpState.callMuted.value &&
                                ai.skydive.agent.brain.FastRoute.online(appContext)
                            ) {
                                val retryKey = AgentPrefs.getEffectiveGeminiApiKey(appContext)
                                if (retryKey.isNotBlank()) startGeminiLiveWithRecovery(retryKey, null)
                            }
                        }, 3_500L)
                        return@runOnMain
                    }
                    McpState.appendLog("Switched to silent zero-beep mic: $reason")
                    if (!voicePipeline.hasApiVoiceConnected()) {
                        McpState.setCaption("Gemini Live unavailable — $reason")
                    }
                    startListening()
                }
            }
        )
    }

    fun startLiveCall() {
        if (ai.skydive.agent.core.JarvisPolicy.asleep(appContext)) return
        runOnMain {
            if (McpState.isInLiveCall.value && JarvisSessionManager.isSessionActive()) return@runOnMain
            cancelPendingRetry()
            cancelPendingNotice()
            cancelEndOfSpeechWatchdog()
            synchronized(pendingSpeakQueue) { pendingSpeakQueue.clear() }
            consecutiveErrorCount = 0
            lastTurnWasVoice.set(true)
            continuousMode.set(true)
            McpState.setCallMuted(false)
            McpState.setLiveCall(true)

            requestAssistantAudioFocus()
            voicePipeline.prewarmSession()

            JarvisSessionManager.startSession(
                context = appContext,
                idleTimeoutMs = AgentPrefs.getVoiceIdlePromptMs(appContext),
                onIdleCheckInSpeak = { idlePrompt ->
                    if (AgentPrefs.getSpeakIdleCheckIn(appContext) &&
                        continuousMode.get() && !McpState.callMuted.value &&
                        !actionInFlight.get() && !voicePipeline.isSpeaking()
                    ) {
                        speak(idlePrompt, fastLocal = false)
                    }
                },
                onOffline = ::switchToOfflineVoice,
                onNetworkRestored = {
                    SmartVoiceKeyHub.clearTransientCooldowns()
                    if (preferredGeminiLive && continuousMode.get() && McpState.isInLiveCall.value &&
                        !liveAudioActive.get() && !McpState.callMuted.value
                    ) {
                        val key = AgentPrefs.getEffectiveGeminiApiKey(appContext)
                        if (key.isNotBlank()) {
                            startGeminiLiveWithRecovery(key, recognizer.also { recognizer = null })
                            return@startSession
                        }
                    }
                    McpState.setLiveModeLabel("Online · Auto")
                    if (continuousMode.get() && !McpState.callMuted.value && !actionInFlight.get() && !listening.get() && !voicePipeline.isSpeaking()) {
                        consecutiveErrorCount = 0
                        startListening()
                    }
                }
            )

            // Promote foreground service AFTER sessionActive=true so Android 14+ grants microphone FGS type!
            McpService.start(appContext, voiceOnly = true)

            if (!ai.skydive.agent.brain.FastRoute.online(appContext)) {
                switchToOfflineVoice()
                return@runOnMain
            }
            val geminiKey = AgentPrefs.getEffectiveGeminiApiKey(appContext)
            val voicePref = AgentPrefs.getActiveVoiceProvider(appContext)
            val cartesiaActive = (voicePref == "cartesia" || voicePref == "auto") && AgentPrefs.hasCartesiaConfigured(appContext)
            val hasAnyBrain = AgentPrefs.hasLiveHybridBrainConfigured(appContext) ||
                ai.skydive.agent.brain.LocalModelManager.activeReadyModel(appContext) != null

            // 1) When Cartesia Sonic 3.6 is active, bypass Gemini Live's AUDIO-only modality mismatch
            //    and stream directly: Zero-Beep Silent Mic -> Smart HybridJarvisBrain -> Single-Context Cartesia WS!
            if (cartesiaActive) {
                preferredGeminiLive = false
                val voiceLabel = AgentPrefs.getCartesiaVoiceName(appContext).ifBlank { "Sonic 3.6" }
                if (!hasAnyBrain) {
                    McpState.setLiveModeLabel("Sonic 3.6 · Add Gemini Key for AI Brain")
                    McpState.setCaption("Cartesia voice active — add a Gemini key in Settings for full intelligence")
                } else {
                    McpState.setLiveModeLabel("Gemini Brain · $voiceLabel")
                    McpState.setCaption("Listening…")
                }
                liveAudioActive.set(false)
                startListening()
                return@runOnMain
            }

            // 2) Direct 1-hop full-duplex Gemini Live Native Audio WebSocket (when Cartesia is not active)
            val useGeminiLive = geminiKey.isNotBlank() && voicePref != "offline" && voicePref != "local_tts"
            if (useGeminiLive) {
                val legacyRec = recognizer
                recognizer = null
                silentSession.stop()
                startGeminiLiveWithRecovery(geminiKey, legacyRec)
                return@runOnMain
            }

            if (AgentPrefs.getSpeakStartupGreeting(appContext)) {
                speak(liveCallGreeting(), fastLocal = false)
            } else {
                McpState.setCaption("Listening…")
                startListening()
            }
        }
    }

    /**
     * Terminates the persistent JARVIS session (`STOP`) and releases all microphone, VAD,
     * WebSocket, and audio focus resources cleanly.
     */
    fun endLiveCall(speakGoodbye: Boolean = false) {
        runOnMain {
            preferredGeminiLive = false
            if (liveAudioActive.getAndSet(false) || liveAudioEngine.isActive()) {
                liveAudioEngine.stopSession()
                McpState.setLiveModeLabel("")
            }
            continuousMode.set(false)
            lastTurnWasVoice.set(false)
            consecutiveErrorCount = 0
            cancelPendingRetry()
            cancelPendingNotice()
            cancelEndOfSpeechWatchdog()
            synchronized(pendingSpeakQueue) { pendingSpeakQueue.clear() }
            bargeInVad.stopMonitoring()
            silentSession.stop()
            listening.set(false)
            runCatching {
                recognizer?.cancel()
                recognizer?.destroy()
            }
            recognizer = null
            voicePipeline.stopAll()
            HybridJarvisBrain.cancelActiveTurn()
            liveAudioActive.set(false)
            liveAudioEngine.stopSession()
            JarvisSessionManager.stopSession()
            McpState.setLiveCall(false)
            McpState.setOrbState(VoiceOrbState.IDLE)
            McpState.setCaption(warmIdlePrompt())
            if (speakGoodbye) {
                val bye = if (McpState.voiceLanguage.value == ai.skydive.agent.core.VoiceLanguagePref.HI_IN) {
                    "ठीक है, फिर बात करते हैं।"
                } else {
                    "Talk soon."
                }
                speak(bye, fastLocal = false)
            } else {
                abandonAssistantAudioFocus()
            }
        }
    }

    fun toggleCallMute() {
        runOnMain {
            if (!McpState.isInLiveCall.value) return@runOnMain
            val nextMuted = !McpState.callMuted.value
            McpState.setCallMuted(nextMuted)
            if (liveAudioActive.get() && liveAudioEngine.isActive()) {
                liveAudioEngine.setMuted(nextMuted)
                if (nextMuted) JarvisSessionManager.pauseSession() else JarvisSessionManager.resumeSession()
                return@runOnMain
            }
            if (nextMuted) {
                cancelPendingRetry()
                cancelEndOfSpeechWatchdog()
                bargeInVad.stopMonitoring()
                silentSession.stop()
                listening.set(false)
                runCatching { recognizer?.cancel() }
                if (voicePipeline.isSpeaking()) voicePipeline.stopAll()
                JarvisSessionManager.pauseSession()
                McpState.setCaption("Mic muted")
            } else {
                consecutiveErrorCount = 0
                continuousMode.set(true)
                lastTurnWasVoice.set(true)
                JarvisSessionManager.resumeSession()
                startListening()
            }
        }
    }

    /**
     * Triggered either by acoustic voice barge-in (`BargeInVadEngine`) or manual orb tap:
     * halts ongoing speech + LLM generation immediately and opens mic for the new instruction.
     */
    fun interruptCallSpeech(onsetTimestampMs: Long = System.currentTimeMillis()) {
        runOnMain {
            if (McpState.callMuted.value) return@runOnMain
            if (liveAudioActive.get() && liveAudioEngine.isActive()) {
                JarvisSessionManager.onBargeInTriggered(onsetTimestampMs)
                liveAudioEngine.interruptSpeech()
                JarvisSessionManager.onBargeInCompleted()
                return@runOnMain
            }
            if (voicePipeline.isSpeaking() || McpState.orbState.value == VoiceOrbState.THINKING) {
                JarvisSessionManager.onBargeInTriggered(onsetTimestampMs)
                bargeIn()
                JarvisSessionManager.onBargeInCompleted()
                continuousMode.set(true)
                lastTurnWasVoice.set(true)
                startListening()
            } else if (!listening.get()) {
                continuousMode.set(true)
                lastTurnWasVoice.set(true)
                startListening()
            }
        }
    }

    fun startListeningFromOverlay() {
        if (ai.skydive.agent.core.JarvisPolicy.asleep(appContext)) return
        runOnMain {
            if (!JarvisSessionManager.isSessionActive()) {
                JarvisSessionManager.startSession(
                    context = appContext,
                    idleTimeoutMs = AgentPrefs.getVoiceIdlePromptMs(appContext),
                    onIdleCheckInSpeak = { idlePrompt ->
                        if (continuousMode.get() && !actionInFlight.get() && !voicePipeline.isSpeaking()) {
                            speak(idlePrompt, fastLocal = false)
                        }
                    },
                    onOffline = ::switchToOfflineVoice,
                onNetworkRestored = {
                        SmartVoiceKeyHub.clearTransientCooldowns()
                        if (continuousMode.get() && !listening.get() && !voicePipeline.isSpeaking()) {
                            startListening()
                        }
                    }
                )
                McpService.start(appContext)
                requestAssistantAudioFocus()
                voicePipeline.prewarmSession()
            }
            if (voicePipeline.isSpeaking()) {
                JarvisSessionManager.onBargeInTriggered()
                bargeIn()
                JarvisSessionManager.onBargeInCompleted()
            }
            consecutiveErrorCount = 0
            lastTurnWasVoice.set(true)
            continuousMode.set(true)
            JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
            McpState.setCaption(warmListeningPrompt())
            startListening()
        }
    }

    fun toggleListening() {
        runOnMain {
            if (McpState.isInLiveCall.value) {
                interruptCallSpeech()
                return@runOnMain
            }
            if (voicePipeline.isSpeaking()) {
                JarvisSessionManager.onBargeInTriggered()
                bargeIn()
                JarvisSessionManager.onBargeInCompleted()
                continuousMode.set(true)
                lastTurnWasVoice.set(true)
                JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
                McpState.setCaption(warmListeningPrompt())
                startListening()
                return@runOnMain
            }
            if (listening.get() || continuousMode.get()) {
                stopListening()
            } else {
                startListeningFromOverlay()
            }
        }
    }

    fun bargeIn() {
        runOnMain {
            cancelPendingRetry()
            cancelPendingNotice()
            cancelEndOfSpeechWatchdog()
            bargeInVad.stopMonitoring()
            retireAnswer()
            if (!listening.get() && !continuousMode.get()) {
                McpState.setOrbState(VoiceOrbState.IDLE)
            }
        }
    }

    fun startListening() {
        if (ai.skydive.agent.core.JarvisPolicy.asleep(appContext)) return
        runOnMain {
            if (McpState.callMuted.value) return@runOnMain
            cancelPendingRetry()
            cancelPendingNotice()
            cancelEndOfSpeechWatchdog()
            bargeInVad.stopMonitoring()

            val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                appContext,
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasMic) {
                continuousMode.set(false)
                lastTurnWasVoice.set(false)
                liveAudioActive.set(false)
                liveAudioEngine.stopSession()
                JarvisSessionManager.stopSession()
                McpState.setOrbState(VoiceOrbState.IDLE)
                McpState.setCaption("Turn on Microphone permission to talk")
                return@runOnMain
            }
            if (voicePipeline.isSpeaking()) {
                voicePipeline.stopAll()
            }
            val geminiKeyForStt = AgentPrefs.getEffectiveGeminiApiKey(appContext)
            if (geminiKeyForStt.isNotEmpty() && ai.skydive.agent.brain.FastRoute.online(appContext)) {
                // Zero-Beep Silent AudioRecord path (eliminates Android Accessibility SpeechRecognizer chimes 100%!)
                runCatching {
                    recognizer?.cancel()
                    recognizer?.destroy()
                }
                recognizer = null
                if (silentSession.isRunning()) {
                    listening.set(true)
                    JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
                    return@runOnMain
                }
                val started = silentSession.start(
                    isAssistantSpeaking = { voicePipeline.isSpeaking() },
                    lastSpeechEndedAtMs = { lastSpokenEndedAtMs },
                    onBargeInDetected = { onsetMs ->
                        runOnMain {
                            if (voicePipeline.isSpeaking()) {
                                JarvisSessionManager.onBargeInTriggered(onsetMs)
                                retireAnswer()
                                JarvisSessionManager.onBargeInCompleted()
                            }
                        }
                    },
                    onSpeechOnset = {
                        runOnMain {
                            JarvisCommandRouter.voiceRevision.incrementAndGet()
                JarvisSessionManager.onSpeechDetectedOnset()
                            McpState.setOrbState(VoiceOrbState.LISTENING)
                        }
                    },
                    onUtteranceWavCaptured = { wavBytes ->
                        val revision = JarvisCommandRouter.voiceRevision.get()
                        Thread {
                            val activeKey = AgentPrefs.getEffectiveGeminiApiKey(appContext)
                            val text = SilentContinuousAudioSession.transcribeWavWithGemini(
                                apiKey = activeKey,
                                wavBytes = wavBytes,
                                langPref = McpState.voiceLanguage.value
                            )
                            runOnMain {
                                if (revision != JarvisCommandRouter.voiceRevision.get() || McpState.callMuted.value ||
                                    !silentSession.isRunning()) return@runOnMain
                                if (!text.isNullOrBlank()) {
                                    handleSpokenText(text)
                                } else if (continuousMode.get() && !McpState.callMuted.value && !voicePipeline.isSpeaking()) {
                                    JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
                                    McpState.setOrbState(VoiceOrbState.LISTENING)
                                }
                            }
                        }.apply { isDaemon = true; start() }
                    },
                    onFallbackWakeNeeded = {
                        runOnMain {
                            if (continuousMode.get() && !McpState.callMuted.value) {
                                startListening()
                            }
                        }
                    }
                )
                if (started) {
                    listening.set(true)
                    JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
                    McpState.setOrbState(VoiceOrbState.LISTENING)
                    McpState.setCaption("Listening…")
                    return@runOnMain
                }
            }

            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                continuousMode.set(false)
                lastTurnWasVoice.set(false)
                liveAudioActive.set(false)
                liveAudioEngine.stopSession()
                JarvisSessionManager.stopSession()
                McpState.setCaption("Voice recognition isn't available on this phone")
                McpState.setOrbState(VoiceOrbState.IDLE)
                return@runOnMain
            }

            ensureRecognizer()
            val langPref = McpState.voiceLanguage.value
            val chosenTag = languageFallbackTag ?: langPref.sttTag
            val preferOffline = !ai.skydive.agent.brain.FastRoute.online(appContext)

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, chosenTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, chosenTag)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                // Fast conversational endpointing (~280-360ms snappy turn-taking)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 320L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 360L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 280L)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    // Keep ONE SpeechRecognizer session open on Android 13+ so Google's start/end earcon
                    // chime does NOT replay after every short pause!
                    putExtra(
                        RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                        RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS
                    )
                    // Balanced pause tolerance: never clips mid-sentence ("Acha, ... Ratan Tata") and never hangs 15s!
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                    val biases = ArrayList<String>().apply {
                        add("JARVIS AI")
                        add("Jarvis")
                        add("AntiGem")
                        add("Ratan Tata")
                        add("Tata Group")
                        add("Wikipedia")
                        add("Reddit")
                        add("ISRO")
                        add("Google AI Studio")
                        add("Gemini")
                        add("explain visually")
                        add("Mahabharat")
                        add("devotional song")
                        add("AI news")
                        add("play the first result")
                        add("play the second one")
                        add("open settings")
                        add("stop talking")
                        add("stop jarvis")
                        add("YouTube")
                        add("Spotify")
                        add("WhatsApp")
                        val ownerName = AgentPrefs.getUserName(appContext)
                        if (ownerName.isNotBlank()) add(ownerName)
                        val activeApp = JarvisContextMemory.activeAppName
                        if (activeApp.isNotBlank()) add(activeApp)
                        val lastQuery = JarvisContextMemory.lastSearchQuery
                        if (lastQuery.isNotBlank()) add(lastQuery)
                        val lastTopic = RichExplanationHub.lastTopicTitle
                        if (lastTopic.isNotBlank()) add(lastTopic)
                    }
                    putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, biases)
                }
            }
            lastPartialTranscript = ""

            listening.set(true)
            JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
            McpState.setCaption(warmListeningPrompt())
            runCatching { recognizer?.startListening(intent) }.onFailure {
                listening.set(false)
                resetRecognizer()
                if (continuousMode.get()) {
                    consecutiveErrorCount++
                    val backoff = (RETRY_BUSY_BACKOFF_MS * consecutiveErrorCount.coerceAtMost(4)).coerceAtMost(2000L)
                    scheduleRetry(backoff)
                } else {
                    McpState.setOrbState(VoiceOrbState.IDLE)
                    McpState.setCaption("Couldn't open the microphone — tap to try again")
                }
            }
        }
    }

    fun stopListening() {
        runOnMain {
            continuousMode.set(false)
            lastTurnWasVoice.set(false)
            consecutiveErrorCount = 0
            cancelPendingRetry()
            cancelPendingNotice()
            cancelEndOfSpeechWatchdog()
            bargeInVad.stopMonitoring()
            silentSession.stop()
            retireAnswer()
            listening.set(false)
            runCatching { recognizer?.cancel() }
            voicePipeline.stopAll()
            HybridJarvisBrain.cancelActiveTurn()
            liveAudioActive.set(false)
            liveAudioEngine.stopSession()
            JarvisSessionManager.stopSession()
            abandonAssistantAudioFocus()
            McpState.setOrbState(VoiceOrbState.IDLE)
            McpState.setCaption(warmIdlePrompt())
        }
    }

    fun speak(text: String, fastLocal: Boolean = false) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (liveAudioActive.get() || liveAudioEngine.isActive()) return
        val norm = cleaned.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        val now = System.currentTimeMillis()
        if (norm.isNotEmpty() && norm == lastSpokenNorm && now - lastSpokenQueuedAtMs in 0L..DUPLICATE_UTTERANCE_WINDOW_MS) {
            return
        }
        lastSpokenNorm = norm
        lastSpokenQueuedAtMs = now
        synchronized(pendingSpeakQueue) { pendingSpeakQueue.clear() }
        runOnMain { cancelPendingNotice() }
        speakInternal(cleaned, fastLocal)
    }

    fun enqueueSpeak(text: String, fastLocal: Boolean = false) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (liveAudioActive.get() || liveAudioEngine.isActive()) return
        val norm = cleaned.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        val now = System.currentTimeMillis()
        if (norm.isNotEmpty() && norm == lastSpokenNorm && now - lastSpokenQueuedAtMs in 0L..DUPLICATE_UTTERANCE_WINDOW_MS) {
            return
        }
        lastSpokenNorm = norm
        lastSpokenQueuedAtMs = now
        runOnMain { cancelPendingNotice() }

        val langPref = McpState.voiceLanguage.value
        val langTag = when {
            SmartLocalBrain.containsDevanagari(cleaned) -> "hi-IN"
            langPref == ai.skydive.agent.core.VoiceLanguagePref.HI_IN -> "hi-IN"
            else -> "en-IN"
        }

        // Fast-path: pipe directly into active gapless Cartesia AudioTrack channel!
        if (voicePipeline.isSpeaking()) {
            val appended = voicePipeline.enqueueNaturalClause(
                text = cleaned,
                languageTag = langTag,
                allowCloudNeural = !fastLocal || voicePipeline.hasApiVoiceConnected(),
                onStart = {
                    ai.skydive.agent.core.SpeechExpression.update(cleaned)
                    lastSpokenText = cleaned
                    McpState.setCaption(cleaned)
                },
                onDone = { onAllSpeechFinished() }
            )
            if (appended) return
        }

        val shouldPlayNow = synchronized(pendingSpeakQueue) {
            if (!voicePipeline.isSpeaking() && pendingSpeakQueue.isEmpty()) {
                true
            } else {
                if (pendingSpeakQueue.lastOrNull()?.first != cleaned) {
                    pendingSpeakQueue.addLast(cleaned to fastLocal)
                }
                false
            }
        }
        if (shouldPlayNow) {
            speakInternal(cleaned, fastLocal)
        }
    }

    private fun onAllSpeechFinished() {
        runOnMain {
            bargeInVad.stopMonitoring()
            lastSpokenEndedAtMs = System.currentTimeMillis()
            val next = synchronized(pendingSpeakQueue) { pendingSpeakQueue.removeFirstOrNull() }
            if (next != null) {
                speakInternal(next.first, next.second)
            } else if (actionInFlight.get() && ai.skydive.agent.brain.ContinuousTaskController.isActive()) {
                // Keep playback idle cleanly while the next continuous-explanation chunk streams in;
                // avoids restarting SpeechRecognizer with an audible gap/beep between book sections.
                McpState.setCaption("Continuing…")
            } else if (continuousMode.get() && !McpState.callMuted.value && !listening.get()) {
                JarvisSessionManager.onTurnCompleted()
                scheduleRetry(POST_TTS_MIC_RESUME_MS)
            } else if (!listening.get()) {
                abandonAssistantAudioFocus()
                McpState.setOrbState(VoiceOrbState.IDLE)
            }
        }
    }

    private fun speakInternal(cleaned: String, fastLocal: Boolean) {
        runOnMain {
            if (liveAudioActive.get() || liveAudioEngine.isActive()) return@runOnMain
            cancelPendingRetry()
            cancelEndOfSpeechWatchdog()
            if (listening.get()) {
                listening.set(false)
                runCatching { recognizer?.cancel() }
            }

            val langPref = McpState.voiceLanguage.value
            val langTag = when {
                SmartLocalBrain.containsDevanagari(cleaned) -> "hi-IN"
                langPref == ai.skydive.agent.core.VoiceLanguagePref.HI_IN -> "hi-IN"
                else -> "en-IN"
            }
            voicePipeline.speakNatural(
                text = cleaned,
                languageTag = langTag,
                allowCloudNeural = !fastLocal || voicePipeline.hasApiVoiceConnected(),
                onStart = {
                    ai.skydive.agent.core.SpeechExpression.update(cleaned)
                    lastSpokenText = cleaned
                    JarvisSessionManager.transitionTo(JarvisSessionState.SPEAKING)
                    McpState.setCaption(cleaned)
                    // Start real-time hardware AEC voice barge-in monitoring while JARVIS speaks!
                    if (continuousMode.get() && !McpState.callMuted.value && !silentSession.isRunning()) {
                        bargeInVad.startMonitoringDuringSpeech { onsetTs ->
                            interruptCallSpeech(onsetTs)
                        }
                    }
                },
                onDone = { onAllSpeechFinished() }
            )
        }
    }

    fun destroy() {
        (appContext as? ai.skydive.agent.SkydiveApplication)?.clearSharedEngineIfSame(this)
        McpState.unregisterSpeakHook(speakHookRef)
        synchronized(pendingSpeakQueue) { pendingSpeakQueue.clear() }
        bargeInVad.stopMonitoring()
        silentSession.stop()
        runOnMain {
            continuousMode.set(false)
            cancelPendingRetry()
            cancelPendingNotice()
            cancelEndOfSpeechWatchdog()
            listening.set(false)
            runCatching {
                recognizer?.cancel()
                recognizer?.destroy()
            }
            recognizer = null
        }
        liveAudioActive.set(false)
        liveAudioEngine.release()
        JarvisSessionManager.stopSession()
        abandonAssistantAudioFocus()
        voicePipeline.release()
        ttsProvider.release()
        runCatching { hybridVoiceScope.cancel() }
    }

    private fun armEndOfSpeechWatchdog() {
        cancelEndOfSpeechWatchdog()
        val watchdog = Runnable {
            endOfSpeechWatchdogRunnable = null
            if (!listening.get() && !actionInFlight.get() && !voicePipeline.isSpeaking() &&
                McpState.orbState.value == VoiceOrbState.THINKING
            ) {
                val fallbackPartial = lastPartialTranscript.trim()
                lastPartialTranscript = ""
                resetRecognizer()
                if (fallbackPartial.length >= 3) {
                    handleSpokenText(fallbackPartial, isFinal = false)
                } else if (continuousMode.get() && !McpState.callMuted.value) {
                    scheduleRetry(RETRY_IDLE_BACKOFF_MS)
                } else {
                    McpState.setOrbState(VoiceOrbState.IDLE)
                }
            }
        }
        endOfSpeechWatchdogRunnable = watchdog
        mainHandler.postDelayed(watchdog, END_OF_SPEECH_WATCHDOG_MS)
    }

    private fun cancelEndOfSpeechWatchdog() {
        endOfSpeechWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        endOfSpeechWatchdogRunnable = null
    }

    private fun scheduleRetry(delayMs: Long) {
        cancelPendingRetry()
        val task = Runnable {
            pendingRetry = null
            if (continuousMode.get() && !McpState.callMuted.value && !listening.get() && !voicePipeline.isSpeaking()) {
                startListening()
            }
        }
        pendingRetry = task
        mainHandler.postDelayed(task, delayMs)
    }

    private fun cancelPendingRetry() {
        pendingRetry?.let { mainHandler.removeCallbacks(it) }
        pendingRetry = null
    }

    private fun schedulePendingReplyWatchdog(startReplySeq: Long) {
        cancelPendingNotice()
        val noticeTask = Runnable {
            pendingNoticeRunnable = null
            if (McpState.currentReplySeq() == startReplySeq && McpState.orbState.value == VoiceOrbState.THINKING) {
                McpState.setCaption("AntiGem is working on it…")
            }
        }
        val timeoutTask = Runnable {
            pendingTimeoutRunnable = null
            if (McpState.currentReplySeq() == startReplySeq && McpState.orbState.value == VoiceOrbState.THINKING) {
                JarvisSessionManager.recordRequestFailure()
                McpState.setCaption("AntiGem timed out — still listening for your next command")
                if (continuousMode.get() && !McpState.callMuted.value) {
                    scheduleRetry(RETRY_IDLE_BACKOFF_MS)
                } else {
                    McpState.setOrbState(VoiceOrbState.IDLE)
                }
            }
        }
        pendingNoticeRunnable = noticeTask
        pendingTimeoutRunnable = timeoutTask
        mainHandler.postDelayed(noticeTask, PENDING_REPLY_NOTICE_MS)
        mainHandler.postDelayed(timeoutTask, REPLY_TIMEOUT_RECOVERY_MS)
    }

    private fun cancelPendingNotice() {
        pendingNoticeRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingNoticeRunnable = null
        pendingTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTimeoutRunnable = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (voicePipeline.isSpeaking()) return
            consecutiveErrorCount = 0
            JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
            McpState.setCaption(warmListeningPrompt())
        }

        override fun onBeginningOfSpeech() {
            if (!voicePipeline.isSpeaking()) {
                JarvisCommandRouter.voiceRevision.incrementAndGet()
                JarvisSessionManager.onSpeechDetectedOnset()
            }
        }

        private var lastRmsPushMs: Long = 0L

        override fun onRmsChanged(rmsdB: Float) {
            if (listening.get() && !voicePipeline.isSpeaking()) {
                val now = System.currentTimeMillis()
                if (now - lastRmsPushMs >= 40L) {
                    lastRmsPushMs = now
                    McpState.setMicRmsDb(rmsdB)
                }
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            listening.set(false)
            JarvisSessionManager.onSpeechEndpointReached()
            if (!voicePipeline.isSpeaking()) {
                JarvisSessionManager.transitionTo(JarvisSessionState.PROCESSING)
                McpState.setCaption("Processing…")
                armEndOfSpeechWatchdog()
            }
        }

        override fun onError(error: Int) {
            cancelEndOfSpeechWatchdog()
            listening.set(false)
            if (voicePipeline.isSpeaking()) return

            if ((error == 12 || error == 13) && languageFallbackTag == null) {
                languageFallbackTag = "en-US"
                McpState.appendLog("Speech pack missing — falling back to en-US")
                scheduleRetry(200L)
                return
            }

            // v3.6 Zero-Ghost policy: NEVER dispatch noisy partial transcripts on ERROR_NO_MATCH!
            if (error == SpeechRecognizer.ERROR_NO_MATCH) {
                lastPartialTranscript = ""
            }

            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                continuousMode.set(false)
                lastTurnWasVoice.set(false)
                liveAudioActive.set(false)
                liveAudioEngine.stopSession()
                JarvisSessionManager.stopSession()
                McpState.setOrbState(VoiceOrbState.IDLE)
                McpState.setCaption("Turn on Microphone permission to talk")
                return
            }

            // CRITICAL: During an active continuous session, NEVER terminate the conversation on silence,
            // recognizer busy blips, or transient network drops!
            if (continuousMode.get() && !McpState.callMuted.value) {
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        consecutiveErrorCount = 0
                        scheduleRetry(RETRY_IDLE_BACKOFF_MS)
                        return
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> {
                        consecutiveErrorCount++
                        JarvisSessionManager.onNetworkLost()
                        McpState.setCaption("Reconnecting voice… (offline commands still ready)")
                        val backoff = (600L * consecutiveErrorCount.coerceAtMost(5)).coerceAtMost(3500L)
                        scheduleRetry(backoff)
                        return
                    }
                    else -> {
                        consecutiveErrorCount++
                        resetRecognizer()
                        val backoff = if (consecutiveErrorCount >= 8) {
                            consecutiveErrorCount = 4
                            McpState.setCaption("Microphone busy — recovering automatically…")
                            3500L
                        } else {
                            (RETRY_BUSY_BACKOFF_MS * consecutiveErrorCount.coerceAtMost(5)).coerceAtMost(2400L)
                        }
                        scheduleRetry(backoff)
                        return
                    }
                }
            }

            continuousMode.set(false)
            lastTurnWasVoice.set(false)
            consecutiveErrorCount = 0
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                resetRecognizer()
            }
            if (!voicePipeline.isSpeaking()) {
                McpState.setOrbState(VoiceOrbState.IDLE)
            }
            McpState.appendLog("Voice error code=$error")
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isEmpty()) return

            if (ai.skydive.agent.automation.PlaybackControl.stopPhrase(partial)) ai.skydive.agent.automation.PlaybackControl.stopNow()
            val normPartial = partial.lowercase(Locale.US).trim()
            if (!ai.skydive.agent.core.JarvisPolicy.exits(partial) && normPartial in END_SESSION_PHRASES) {
                endLiveCall(speakGoodbye = true)
                return
            }
            if (SpeechSilence.matches(partial)) {
                if (voicePipeline.isSpeaking()) bargeIn()
                return
            }
            if (!ai.skydive.agent.core.JarvisPolicy.exits(partial) && SmartLocalBrain.isImmediateStopPhrase(partial)) {
                bargeIn()
                McpState.recordLocalExchange(partial, "Stopped.", source = "voice")
                if (continuousMode.get() && !McpState.callMuted.value) {
                    scheduleRetry(RETRY_IDLE_BACKOFF_MS)
                }
                return
            }
            if (voicePipeline.isSpeaking()) return
            if (partial.length >= 2) {
                lastPartialTranscript = partial
                JarvisSessionManager.transitionTo(JarvisSessionState.RECOGNIZING_SPEECH)
            }
            McpState.setCaption(partial)
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            // Android 13+ continuous segmented session: process each spoken phrase without restarting the mic!
            val candidates = segmentResults
                .getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            val spoken = pickSharpestTranscript(candidates)
            if (spoken.isEmpty()) return
            if (McpState.callMuted.value || spoken.isBlank() && voicePipeline.isSpeaking()) return
            lastPartialTranscript = ""
            cancelEndOfSpeechWatchdog()
            handleSpokenText(spoken)
        }

        override fun onEndOfSegmentedSession() {
            cancelEndOfSpeechWatchdog()
            listening.set(false)
            if (continuousMode.get() && !McpState.callMuted.value && !voicePipeline.isSpeaking()) {
                scheduleRetry(RETRY_IDLE_BACKOFF_MS)
            }
        }

        override fun onResults(results: Bundle?) {
            cancelEndOfSpeechWatchdog()
            listening.set(false)
            val candidates = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            val bestFinal = pickSharpestTranscript(candidates)
            val spoken = bestFinal.ifBlank { lastPartialTranscript }
            if (McpState.callMuted.value || spoken.isBlank() && voicePipeline.isSpeaking()) return
            lastPartialTranscript = ""
            if (spoken.isEmpty()) {
                if (continuousMode.get()) {
                    scheduleRetry(RETRY_IDLE_BACKOFF_MS)
                } else {
                    McpState.setOrbState(VoiceOrbState.IDLE)
                    McpState.setCaption(warmIdlePrompt())
                }
                return
            }
            handleSpokenText(spoken, isFinal = bestFinal.isNotBlank())
        }

        private fun pickSharpestTranscript(candidates: List<String>): String {
            if (candidates.isEmpty()) return ""
            if (candidates.size == 1) return candidates.first()
            val sharpTerms = listOf(
                "stop jarvis", "stop talking", "first result", "second one", "second video",
                "mahabharat", "devotional", "ai news", "settings", "youtube", "whatsapp",
                "facebook", "scroll", "childhood", "early life", "education", "career"
            )
            return candidates.maxByOrNull { c ->
                val l = c.lowercase(Locale.US)
                var score = 0
                if (SmartLocalBrain.isImmediateStopPhrase(c)) score += 30
                if (sharpTerms.any { l.contains(it) }) score += 12
                if (c === candidates.first()) score += 5
                score
            } ?: candidates.first()
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun ensureRecognizer() {
        if (recognizer != null) return
        val local = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !ai.skydive.agent.brain.FastRoute.online(appContext) && SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext))
            runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext) }.getOrNull() else null
        recognizer = (local ?: SpeechRecognizer.createSpeechRecognizer(appContext)).apply {
            setRecognitionListener(listener)
        }
    }

    private fun resetRecognizer() {
        runCatching {
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
    }

    private val speechGeneration = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var voiceTurn: kotlinx.coroutines.Job? = null
    private fun retireAnswer() {
        speechGeneration.incrementAndGet()
        JarvisCommandRouter.voiceRevision.incrementAndGet()
        voiceTurn?.cancel()
        voiceTurn = null
        actionInFlight.set(false)
        ai.skydive.agent.brain.ContinuousTaskController.pause("interrupted")
        ai.skydive.agent.brain.VisualKnowledge.stopBackground()
        HybridJarvisBrain.cancelActiveTurn()
        synchronized(pendingSpeakQueue) { pendingSpeakQueue.clear() }
        voicePipeline.stopAll()
    }

    private val hybridVoiceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun isHeadsetConnected(): Boolean = runCatching {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@runCatching false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        } else {
            false
        }
    }.getOrDefault(false)

    private fun isLikelySelfEcho(candidate: String): Boolean {
        val prev = lastSpokenText
        if (prev.isBlank() || (!voicePipeline.isSpeaking() && System.currentTimeMillis() - lastSpokenEndedAtMs > SELF_ECHO_WINDOW_MS)) return false
        if (isHeadsetConnected()) return false
        val normCand = candidate.trim().lowercase(Locale.US)
        if (IMPERATIVE_PREFIXES.any { normCand.startsWith(it) }) return false
        val cWords = normCand.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.toSet()
        if (cWords.isEmpty()) return false
        val pWords = prev.lowercase(Locale.US).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.toSet()
        if (pWords.isEmpty()) return false
        val overlap = cWords.count { it in pWords }.toFloat() / cWords.size.toFloat()
        return overlap >= 0.84f
    }

    internal fun handleSpokenText(utterance: String, isFinal: Boolean = true) {
        val deduped = AndroidTtsProvider.collapseStutteredWords(utterance)
        val norm = deduped.lowercase(Locale.US).replace(Regex("[.?!।,\\s]+"), " ").trim()
        if (norm.isEmpty()) {
            if (continuousMode.get()) runOnMain { scheduleRetry(RETRY_IDLE_BACKOFF_MS) }
            return
        }

        val now = System.currentTimeMillis()
        if (SpeechSilence.matches(deduped)) {
            runOnMain {
                bargeIn()
                McpState.setCaption("")
                if (continuousMode.get() && !McpState.callMuted.value) {
                    JarvisSessionManager.transitionTo(JarvisSessionState.LISTENING)
                    if (!silentSession.isRunning() && !listening.get()) scheduleRetry(RETRY_IDLE_BACKOFF_MS)
                }
            }
            return
        }
        if (ai.skydive.agent.automation.PlaybackControl.stopPhrase(deduped)) ai.skydive.agent.automation.PlaybackControl.stopNow()
        if (ai.skydive.agent.core.JarvisPolicy.exits(deduped)) {
            ai.skydive.agent.core.JarvisPolicy.exit(appContext, goHome = true)
            return
        }
        if (norm in END_SESSION_PHRASES) {
            endLiveCall(speakGoodbye = true)
            return
        }

        if (!SmartLocalBrain.isImmediateStopPhrase(deduped)) {
            if (isLikelySelfEcho(deduped)) {
                McpState.appendLog("Ignored mic self-echo")
                if (continuousMode.get()) runOnMain { scheduleRetry(RETRY_IDLE_BACKOFF_MS) }
                return
            }
            if (norm == lastDispatchedNorm && now - lastDispatchedAtMs < DUPLICATE_UTTERANCE_WINDOW_MS &&
                !norm.startsWith("scroll") && !norm.startsWith("volume") && norm != "go back"
            ) {
                JarvisSessionManager.recordDuplicatePrevented()
                McpState.appendLog("Ignored duplicate voice command: $norm")
                if (continuousMode.get()) runOnMain { scheduleRetry(RETRY_IDLE_BACKOFF_MS) }
                return
            }
        }

        // Preempt any stale in-flight turn immediately when the user issues a fresh spoken command!
        retireAnswer()
        val turn = speechGeneration.get()

        lastDispatchedNorm = norm
        lastDispatchedAtMs = now
        consecutiveErrorCount = 0
        lastTurnWasVoice.set(true)
        actionInFlight.set(true)
        JarvisSessionManager.onTurnDispatched(now)

        voiceTurn = hybridVoiceScope.launch {
            try {
                JarvisCommandRouter.handle(
                    context = appContext,
                    backend = backend,
                    rawText = deduped,
                    source = "voice",
                    callbacks = object : JarvisCommandRouter.Callbacks {
                        override val speakReply: Boolean = true
                        override fun onBargeIn() {
                            if (turn != speechGeneration.get()) return
                            synchronized(pendingSpeakQueue) { pendingSpeakQueue.clear() }
                            voicePipeline.stopAll()
                        }
                        override fun onSpeak(text: String, fastLocal: Boolean) = runOnMain {
                            if (turn == speechGeneration.get() && !McpState.callMuted.value) speak(text, fastLocal)
                        }
                        override fun onEnqueueSpeak(text: String, fastLocal: Boolean) = runOnMain {
                            if (turn == speechGeneration.get() && !McpState.callMuted.value) enqueueSpeak(text, fastLocal)
                        }
                        override fun onPauseVoiceLoop() {
                            if (norm in END_SESSION_PHRASES || norm in setOf("bye", "goodbye", "good night", "alvida", "अलविदा")) {
                                endLiveCall(speakGoodbye = false)
                            } else if (continuousMode.get()) {
                                lastTurnWasVoice.set(true)
                            }
                        }
                        override fun onKeepVoiceLoop() {
                            continuousMode.set(true)
                            lastTurnWasVoice.set(true)
                        }
                        override fun onWaitForMcpReply(seqBefore: Long) {
                            runOnMain { schedulePendingReplyWatchdog(seqBefore) }
                        }
                    },
                    finalTranscript = isFinal
                )
            } finally {
                if (turn == speechGeneration.get()) actionInFlight.set(false)
                mainHandler.postDelayed({
                    if (turn != speechGeneration.get()) return@postDelayed
                    if (continuousMode.get() && !McpState.callMuted.value && !listening.get() &&
                        !voicePipeline.isSpeaking() && !actionInFlight.get() &&
                        pendingNoticeRunnable == null
                    ) {
                        startListening()
                    }
                }, 140L)
            }
        }
    }
}
