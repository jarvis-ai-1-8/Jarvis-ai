package ai.skydive.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import ai.skydive.agent.R
import ai.skydive.agent.agent.PhoneAgentBackend
import ai.skydive.agent.brain.RichExplanationCard
import ai.skydive.agent.overlay.HoloDossier
import ai.skydive.agent.core.AgentMode
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.PendingConfirmation
import ai.skydive.agent.core.VoiceLanguagePref
import ai.skydive.agent.mcp.McpServer
import ai.skydive.agent.voice.AndroidTtsProvider
import ai.skydive.agent.voice.NaturalVoicePipeline
import ai.skydive.agent.voice.SmartLocalBrain
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

enum class VoiceOrbState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

data class OverlayBadge(
    val number: Int,
    val centerX: Float,
    val centerY: Float,
    val label: String = "",
    val source: ai.skydive.agent.accessibility.UiNodeSnapshot? = null
)

data class TaskProgressState(
    val percent: Int,
    val label: String = ""
)

data class CursorEvent(
    val xPx: Float,
    val yPx: Float,
    val press: Boolean = false,
    val travelMs: Long = 100L,
    val label: String = "",
    val longPress: Boolean = false,
    val seq: Long = System.nanoTime()
)

data class OverlayHighlight(
    val leftPx: Float,
    val topPx: Float,
    val rightPx: Float,
    val bottomPx: Float,
    val label: String,
    val pointerX: Float = (leftPx + rightPx) / 2f,
    val pointerY: Float = (topPx + bottomPx) / 2f,
    val kind: String = "spotlight",
    val badges: List<OverlayBadge> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val autoExpireMs: Long = 0L,
    val sourceWindow: Pair<String,Int>? = null
)

data class ActivityLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val message: String
)

data class RemoteProgress(
    val id: String,
    val start: Long,
    val stage: String = "Queued for AntiGem",
    val percent: Int = 1,
    val end: Long? = null,
    val showPercent: Boolean = false
)

data class PendingUserMessage(
    val generation: String = McpState.generation,
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val source: String,
    val text: String
)

data class AgentReplyMessage(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val text: String,
    val spoken: Boolean = false
)

data class ChatTimelineItem(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val sender: String,
    val text: String,
    val source: String = "chat",
    val richCard: RichExplanationCard? = null
)

/**
 * Thread-safe singleton state hub bridging McpServer, PhoneAgentBackend, OverlayService,
 * VoiceAssistantEngine, and the Compose UI.
 */
object McpState {

    private const val MAX_LOGS = 60
    private const val MAX_MESSAGES = 120
    private val lock = Object()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _activePort = MutableStateFlow(AgentPrefs.DEFAULT_PORT)
    val activePort: StateFlow<Int> = _activePort.asStateFlow()

    private val _tokenRevision = MutableStateFlow(0)
    val tokenRevision: StateFlow<Int> = _tokenRevision.asStateFlow()

    fun notifyTokenRotated() {
        _tokenRevision.value = _tokenRevision.value + 1
    }

    private val _prefsRevision = MutableStateFlow(0)
    val prefsRevision: StateFlow<Int> = _prefsRevision.asStateFlow()

    fun notifyPrefsUpdated() {
        _prefsRevision.value = _prefsRevision.value + 1
    }

    fun setActivePort(port: Int) {
        if (port in 1024..65535) {
            _activePort.value = port
        }
    }

    private val _agentConnected = MutableStateFlow(false)
    val agentConnected: StateFlow<Boolean> = _agentConnected.asStateFlow()

    private val _lastSeenMs = MutableStateFlow(0L)
    val lastSeenMs: StateFlow<Long> = _lastSeenMs.asStateFlow()

    private val _lastPolledAtMs = MutableStateFlow(0L)
    val lastPolledAtMs: StateFlow<Long> = _lastPolledAtMs.asStateFlow()

    private val activeWaiters = AtomicInteger(0)

    private val _appInForeground = MutableStateFlow(false)
    val appInForeground: StateFlow<Boolean> = _appInForeground.asStateFlow()

    private val _inPipMode = MutableStateFlow(false)
    val inPipMode: StateFlow<Boolean> = _inPipMode.asStateFlow()

    fun setInPipMode(active: Boolean) {
        _inPipMode.value = active
    }

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _activeListenerCount = MutableStateFlow(0)
    val activeListenerCount: StateFlow<Int> = _activeListenerCount.asStateFlow()

    private val _lastServerError = MutableStateFlow<String?>(null)
    val lastServerError: StateFlow<String?> = _lastServerError.asStateFlow()

    private val _lastRequestLatencyMs = MutableStateFlow(0L)
    val lastRequestLatencyMs: StateFlow<Long> = _lastRequestLatencyMs.asStateFlow()

    private val _adsSkippedCount = MutableStateFlow(0)
    val adsSkippedCount: StateFlow<Int> = _adsSkippedCount.asStateFlow()

    private val _brainLive = MutableStateFlow(false)
    val brainLive: StateFlow<Boolean> = _brainLive.asStateFlow()

    fun isAgentActivelyListening(): Boolean {
        if (ai.skydive.agent.core.JarvisPolicy.sleeping) return false
        if (activeWaiters.get() > 0) {
            if (!_brainLive.value) _brainLive.value = true
            return true
        }
        val last = _lastPolledAtMs.value
        val active = _agentConnected.value && last > 0L && (System.currentTimeMillis() - last) < 35_000L
        if (_brainLive.value != active) _brainLive.value = active
        return active
    }

    private fun refreshBrainLive() {
        if (ai.skydive.agent.core.JarvisPolicy.sleeping) { _brainLive.value=false; return }
        val last = _lastPolledAtMs.value
        _brainLive.value = activeWaiters.get() > 0 ||
            (_agentConnected.value && last > 0L && (System.currentTimeMillis() - last) < 35_000L)
    }

    fun setAppInForeground(inForeground: Boolean) {
        _appInForeground.value = inForeground
        if (inForeground) clearCursor()
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
    }

    fun setAdsSkippedCount(count: Int) {
        _adsSkippedCount.value = count.coerceAtLeast(0)
    }

    private val _autoScrollRunning = MutableStateFlow(false)
    val autoScrollRunning: StateFlow<Boolean> = _autoScrollRunning.asStateFlow()

    fun setAutoScrollRunning(running: Boolean) {
        _autoScrollRunning.value = running
    }

    private val _reelsAutoScrollRunning = MutableStateFlow(false)
    val reelsAutoScrollRunning: StateFlow<Boolean> = _reelsAutoScrollRunning.asStateFlow()

    fun setReelsAutoScrollRunning(running: Boolean) {
        _reelsAutoScrollRunning.value = running
    }

    private val _automationRevision = MutableStateFlow(0)
    val automationRevision: StateFlow<Int> = _automationRevision.asStateFlow()

    fun bumpAutomationRevision() {
        _automationRevision.value += 1
    }

    fun setLastServerError(error: String?) {
        _lastServerError.value = error
    }

    fun recordRequestLatency(latencyMs: Long) {
        _lastRequestLatencyMs.value = latencyMs.coerceAtLeast(0L)
    }

    fun disconnectAgent(reason: String = "session_closed") {
        val wasConnected = _agentConnected.value
        _agentConnected.value = false
        _brainLive.value = false
        _lastPolledAtMs.value = 0L
        remote.value = null
        if (wasConnected) {
            appendLog("Assistant disconnected ($reason)")
        }
    }

    private val _mode = MutableStateFlow(AgentMode.ACT)
    val mode: StateFlow<AgentMode> = _mode.asStateFlow()

    private val _orbState = MutableStateFlow(VoiceOrbState.IDLE)
    val orbState: StateFlow<VoiceOrbState> = _orbState.asStateFlow()

    private val _micRmsDb = MutableStateFlow(0f)
    val micRmsDb: StateFlow<Float> = _micRmsDb.asStateFlow()

    private val _voiceLanguage = MutableStateFlow(VoiceLanguagePref.AUTO)
    val voiceLanguage: StateFlow<VoiceLanguagePref> = _voiceLanguage.asStateFlow()

    private val _jarvisCharacter = MutableStateFlow(AgentPrefs.DEFAULT_JARVIS_CHARACTER)
    val jarvisCharacter: StateFlow<String> = _jarvisCharacter.asStateFlow()

    fun setJarvisCharacter(characterId: String) {
        val validIds = AgentPrefs.JARVIS_CHARACTERS.map { it.first }.toSet()
        val clean = characterId.trim().lowercase().takeIf { it in validIds }
            ?: AgentPrefs.DEFAULT_JARVIS_CHARACTER
        _jarvisCharacter.value = clean
    }

    private val _colorPalette = MutableStateFlow(AgentPrefs.DEFAULT_COLOR_PALETTE)
    val colorPalette: StateFlow<String> = _colorPalette.asStateFlow()

    fun setColorPalette(paletteId: String) {
        val clean = paletteId.trim().lowercase().takeIf { it in AgentPrefs.COLOR_PALETTE_IDS }
            ?: AgentPrefs.DEFAULT_COLOR_PALETTE
        _colorPalette.value = clean
    }

    private val _fontPreset = MutableStateFlow(AgentPrefs.DEFAULT_FONT_PRESET)
    val fontPreset: StateFlow<String> = _fontPreset.asStateFlow()

    fun setFontPreset(presetId: String) {
        val clean = presetId.trim().lowercase().takeIf { it in AgentPrefs.FONT_PRESET_IDS }
            ?: AgentPrefs.DEFAULT_FONT_PRESET
        _fontPreset.value = clean
    }

    private val replyWaitLock = Object()
    @Volatile
    private var lastReplySeq: Long = 0L
    @Volatile
    private var latestReplyText: String = ""

    fun currentReplySeq(): Long = synchronized(replyWaitLock) { lastReplySeq }

    private val _pendingConfirmation = MutableStateFlow<PendingConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _isInLiveCall = MutableStateFlow(false)
    val isInLiveCall: StateFlow<Boolean> = _isInLiveCall.asStateFlow()

    private val _callStartedAtMs = MutableStateFlow(0L)
    val callStartedAtMs: StateFlow<Long> = _callStartedAtMs.asStateFlow()

    private val _callMuted = MutableStateFlow(false)
    val callMuted: StateFlow<Boolean> = _callMuted.asStateFlow()

    private val _speakAmplitude = MutableStateFlow(0f)
    val speakAmplitude: StateFlow<Float> = _speakAmplitude.asStateFlow()

    private val _taskProgress = MutableStateFlow<TaskProgressState?>(null)
    val taskProgress: StateFlow<TaskProgressState?> = _taskProgress.asStateFlow()

    fun setTaskProgress(percent: Int?, label: String = "") {
        _taskProgress.value = percent?.let { TaskProgressState(it.coerceIn(0, 100), label.trim()) }
    }

    private val _liveModeLabel = MutableStateFlow("")
    val liveModeLabel: StateFlow<String> = _liveModeLabel.asStateFlow()

    fun setLiveCall(active: Boolean) {
        _isInLiveCall.value = active
        _callStartedAtMs.value = if (active) System.currentTimeMillis() else 0L
        if (!active) {
            _callMuted.value = false
            _speakAmplitude.value = 0f
            _taskProgress.value = null
            _liveModeLabel.value = ""
        }
    }

    fun setLiveModeLabel(label: String) {
        _liveModeLabel.value = label.trim()
    }

    fun setCallMuted(muted: Boolean) {
        _callMuted.value = muted
    }

    fun setSpeakAmplitude(amp: Float) {
        _speakAmplitude.value = amp.coerceIn(0f, 1f)
    }

    private val _caption = MutableStateFlow("JARVIS AI ready")
    val caption: StateFlow<String> = _caption.asStateFlow()

    private val _highlight = MutableStateFlow<OverlayHighlight?>(null)
    val highlight: StateFlow<OverlayHighlight?> = _highlight.asStateFlow()

    // Diagnostic snapshot only. All animation and movement use cursorEvents.
    class CursorSnapshot {
        @Volatile var value: CursorEvent? = null
            internal set
    }
    val cursorEvent = CursorSnapshot()

    // Non-conflated stream so rapid swipe(start)->swipe(end) cursor events are never dropped
    private val _cursorEvents = MutableSharedFlow<CursorEvent>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val cursorEvents: SharedFlow<CursorEvent> = _cursorEvents.asSharedFlow()

    private val _cursorClearSignal = MutableStateFlow(0L)
    val cursorClearSignal: StateFlow<Long> = _cursorClearSignal.asStateFlow()

    fun notifyCursorPoint(
        xPx: Float,
        yPx: Float,
        press: Boolean = false,
        travelMs: Long = 155L,
        label: String = "",
        longPress: Boolean = false
    ) {
        if (!xPx.isFinite() || !yPx.isFinite()) return
        val ev = CursorEvent(
            xPx = xPx,
            yPx = yPx,
            press = press,
            travelMs = travelMs,
            label = label.trim().take(28),
            longPress = longPress
        )
        cursorEvent.value = ev
        _cursorEvents.tryEmit(ev)
    }

    fun clearCursor() {
        cursorEvent.value = null
        _cursorClearSignal.value = _cursorClearSignal.value + 1L
    }

    private val _holoDossier = MutableStateFlow<HoloDossier?>(null)
    val holoDossier: StateFlow<HoloDossier?> = _holoDossier.asStateFlow()

    fun setHoloDossier(dossier: HoloDossier?) {
        _holoDossier.value = dossier
    }

    fun replaceBrief(id: String, value: ai.skydive.agent.brain.VisualBrief?): Boolean {
        val current = _holoDossier.value ?: return false
        if (current.brief?.id != id) return false
        return _holoDossier.compareAndSet(current, value?.dossier())
    }

    fun clearHoloDossier() {
        _holoDossier.value = null
    }

    fun updateHoloDossierPhotos(dossierId: String, photos: List<ai.skydive.agent.brain.RichMediaImage>) {
        val cur = _holoDossier.value ?: return
        if (cur.id != dossierId || photos.isEmpty()) return
        val merged = (cur.photos + photos).distinctBy { it.url }.take(4)
        if (merged.size != cur.photos.size) {
            _holoDossier.value = cur.copy(photos = merged)
        }
    }

    private val _logs = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
    val logs: StateFlow<List<ActivityLogEntry>> = _logs.asStateFlow()

    private val _pendingUserMessages = MutableStateFlow<List<PendingUserMessage>>(emptyList())
    val pendingUserMessages: StateFlow<List<PendingUserMessage>> = _pendingUserMessages.asStateFlow()

    private val _agentReplies = MutableStateFlow<List<AgentReplyMessage>>(emptyList())
    val agentReplies: StateFlow<List<AgentReplyMessage>> = _agentReplies.asStateFlow()

    private val _chatTimeline = MutableStateFlow<List<ChatTimelineItem>>(emptyList())
    val chatTimeline: StateFlow<List<ChatTimelineItem>> = _chatTimeline.asStateFlow()

    @Volatile private var speakHook: ((String) -> Unit)? = null
    @Volatile private var liveFeedbackHook: ((String?) -> Unit)? = null
    @Volatile private var speakFastHook: ((String) -> Unit)? = null
    @Volatile private var stopSpeechHook: (() -> Unit)? = null
    @Volatile private var overlayVoiceToggleHook: (() -> Unit)? = null
    @Volatile private var ttsReadyHook: (() -> Boolean)? = null
    @Volatile private var backgroundSpeakHook: ((String) -> Unit)? = null
    @Volatile private var backgroundTtsReadyHook: (() -> Boolean)? = null

    fun isTtsReady(): Boolean =
        (ttsReadyHook?.invoke() ?: false) || (backgroundTtsReadyHook?.invoke() ?: false)

    @Volatile var generation = UUID.randomUUID().toString()
        private set

    fun cancelQueuedWork() = synchronized(lock) {
        generation = UUID.randomUUID().toString()
        remote.value = null
        visualReplies.values.forEach { it.complete("") }
        _pendingUserMessages.value = emptyList()
        lock.notifyAll()
    }

    fun setRunning(value: Boolean) {
        _running.value = value
        if (value) {
            _lastServerError.value = null
        } else {
            cancelQueuedWork()
            _lastPolledAtMs.value = 0L
            _agentConnected.value = false
            _brainLive.value = false
            synchronized(lock) { lock.notifyAll() }
            synchronized(replyWaitLock) { replyWaitLock.notifyAll() }
        }
    }

    fun markAgentConnected(trigger: String) {
        if (ai.skydive.agent.core.JarvisPolicy.sleeping) return
        val now = System.currentTimeMillis()
        val wasConnected = _agentConnected.value
        _agentConnected.value = true
        _lastSeenMs.value = now
        refreshBrainLive()
        if (!wasConnected) {
            appendLog("Assistant connected ($trigger)")
        }
    }

    fun touchAgentActivity() {
        _lastSeenMs.value = System.currentTimeMillis()
    }

    fun setMode(mode: AgentMode) {
        if (mode == AgentMode.PAUSE) cancelQueuedWork()
        _mode.value = mode
    }

    fun setOrbState(state: VoiceOrbState) {
        _orbState.value = state
        if (state != VoiceOrbState.LISTENING) {
            _micRmsDb.value = 0f
        }
    }

    fun setMicRmsDb(rmsDb: Float) {
        val normalized = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
        _micRmsDb.value = normalized
    }

    fun setVoiceLanguage(pref: VoiceLanguagePref) {
        _voiceLanguage.value = pref
    }

    private var confirmationStartedAt = 0L
    @Synchronized fun requestConfirmation(confirmation: PendingConfirmation) {
        confirmationStartedAt = android.os.SystemClock.elapsedRealtime()
        _pendingConfirmation.value = confirmation
        appendLog("Waiting for confirmation: ${confirmation.title}")
    }

    /** Voice and the confirmation sheet race for the same one-use request. */
    @Synchronized internal fun consumeConfirmation(expected: PendingConfirmation, voice: Boolean = false): Boolean {
        if (_pendingConfirmation.value !== expected) return false
        val age = android.os.SystemClock.elapsedRealtime() - confirmationStartedAt
        _pendingConfirmation.value = null
        return !voice || age in 0L..60_000L
    }

    @Synchronized fun clearConfirmation() {
        _pendingConfirmation.value = null
    }

    fun setCaption(text: String) {
        _caption.value = text
    }

    fun setHighlight(target: OverlayHighlight?) {
        _highlight.value = target
    }

    fun appendLog(message: String) {
        val entry = ActivityLogEntry(message = message)
        synchronized(lock) {
            val next = (_logs.value + entry).takeLast(MAX_LOGS)
            _logs.value = next
        }
    }

    fun clearLogs() {
        synchronized(lock) {
            _logs.value = emptyList()
        }
    }

    fun clearChatTimeline() {
        synchronized(lock) {
            _chatTimeline.value = emptyList()
        }
    }

    fun recordLocalExchange(userText: String, assistantReply: String, source: String = "chat") {
        val u = userText.trim()
        val a = ai.skydive.agent.core.MemoryStore.stripMemoryBlocks(assistantReply).trim()
        synchronized(lock) {
            val additions = buildList {
                if (u.isNotEmpty()) add(ChatTimelineItem(sender = "user", text = u, source = source))
                if (a.isNotEmpty()) add(ChatTimelineItem(sender = "agent", text = a, source = source))
            }
            if (additions.isNotEmpty()) {
                _chatTimeline.value = (_chatTimeline.value + additions).takeLast(MAX_MESSAGES)
            }
        }
        if (a.isNotEmpty()) {
            _caption.value = a
        }
    }

    fun recordRichExchange(userText: String, card: RichExplanationCard, source: String = "chat") {
        val u = userText.trim()
        synchronized(lock) {
            val additions = buildList {
                if (u.isNotEmpty()) add(ChatTimelineItem(sender = "user", text = u, source = source))
                add(
                    ChatTimelineItem(
                        sender = "agent",
                        text = card.summary,
                        source = source,
                        richCard = card
                    )
                )
            }
            _chatTimeline.value = (_chatTimeline.value + additions).takeLast(MAX_MESSAGES)
        }
        _caption.value = card.spokenSummary.ifBlank { card.title }
    }

    fun appendTranscriptMessage(sender: String, text: String, source: String = "voice") {
        val clean = text.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val item = ChatTimelineItem(sender = sender, text = clean, source = source)
            _chatTimeline.value = (_chatTimeline.value + item).takeLast(MAX_MESSAGES)
        }
        if (sender == "agent") {
            _caption.value = clean
        }
    }

    private val remote = MutableStateFlow<RemoteProgress?>(null)
    val remoteProgress = remote.asStateFlow()
    fun updateRemote(id: String, stage: String, percent: Int, complete: Boolean = false) {
        val current = remote.value ?: return
        if (id != current.id || current.end != null) return
        remote.compareAndSet(current, current.copy(stage = stage, percent = if (complete) 100 else percent.coerceIn(current.percent, 95),
            end = if (complete) System.currentTimeMillis() else null))
    }

    private val visualReplies = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<String>>()

    suspend fun requestVisualExample(subject: String, trends: Boolean = false, flow: Boolean = false): String? {
        if (!isAgentActivelyListening()) return null
        val item = PendingUserMessage(source = if (flow) "flow_illustration" else if (trends) "trend_search" else "visual_example", text = subject)
        val reply = kotlinx.coroutines.CompletableDeferred<String>()
        visualReplies[item.id] = reply
        try {
            synchronized(lock) {
                if (item.generation != generation || _pendingUserMessages.value.size >= MAX_MESSAGES) return null
                _pendingUserMessages.value = _pendingUserMessages.value + item
                lock.notifyAll()
            }
            return kotlinx.coroutines.withTimeoutOrNull(if (flow) 155_000L else if (trends) 4200L else 15_000L) { reply.await() }?.takeIf { it.isNotBlank() }
        } finally {
            visualReplies.remove(item.id)
            synchronized(lock) { _pendingUserMessages.value = _pendingUserMessages.value.filterNot { it.id == item.id } }
        }
    }

    fun acceptVisualExample(id: String, text: String): Boolean =
        visualReplies[id]?.complete(text.trim().take(if (text.startsWith("data:image/jpeg;base64,")) 480_000 else 16000)) == true

    fun enqueueUserMessage(text: String, source: String = "chat"): PendingUserMessage {
        val trimmed = text.trim()
        val pending = PendingUserMessage(source = source, text = trimmed)
        if (ai.skydive.agent.core.JarvisPolicy.sleeping) return pending
        val timelineItem = ChatTimelineItem(sender = "user", text = trimmed, source = source)
        synchronized(lock) {
            if (pending.generation != generation || ai.skydive.agent.core.JarvisPolicy.sleeping) return pending
            if (source in setOf("chat","voice","jarvis_parallel")) {
                val isDeep = source == "jarvis_parallel" ||
                    ai.skydive.agent.brain.JarvisCommandRouter.classifyHeavyAntiGemTask(trimmed) in setOf("image_gen", "video_gen", "deep_task") ||
                    trimmed.startsWith("[PARALLEL_TASK]")
                remote.value = RemoteProgress(
                    id = pending.id,
                    start = pending.timestampMs,
                    stage = if (isDeep) "Working on task" else "Sent to AntiGem",
                    percent = if (isDeep) 10 else 0,
                    showPercent = isDeep
                )
            }
            _pendingUserMessages.value = (_pendingUserMessages.value + pending).takeLast(MAX_MESSAGES)
            _chatTimeline.value = (_chatTimeline.value + timelineItem).takeLast(MAX_MESSAGES)
            lock.notifyAll()
        }
        _caption.value = trimmed
        appendLog("Message queued ($source, ${trimmed.length} characters)")
        return pending
    }

    fun pollUserMessages(clear: Boolean = true): List<PendingUserMessage> {
        _lastPolledAtMs.value = System.currentTimeMillis()
        refreshBrainLive()
        synchronized(lock) {
            val snapshot = _pendingUserMessages.value
            if (clear && snapshot.isNotEmpty()) {
                _pendingUserMessages.value = emptyList()
            }
            return snapshot
        }
    }

    fun waitForUserMessage(timeoutMs: Long, clear: Boolean = true): List<PendingUserMessage> {
        _lastPolledAtMs.value = System.currentTimeMillis()
        val clampedTimeout = timeoutMs.coerceIn(50L, 45_000L)
        val deadline = System.currentTimeMillis() + clampedTimeout
        val count = activeWaiters.incrementAndGet()
        _activeListenerCount.value = count
        refreshBrainLive()
        try {
            synchronized(lock) {
                while (_pendingUserMessages.value.isEmpty() && _running.value && !ai.skydive.agent.core.JarvisPolicy.sleeping) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0L) break
                    try {
                        lock.wait(remaining)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
                _lastPolledAtMs.value = System.currentTimeMillis()
                val snapshot = _pendingUserMessages.value
                if (clear && snapshot.isNotEmpty()) {
                    _pendingUserMessages.value = emptyList()
                }
                return snapshot
            }
        } finally {
            val remaining = activeWaiters.decrementAndGet().coerceAtLeast(0)
            _activeListenerCount.value = remaining
            refreshBrainLive()
        }
    }

    fun enqueueAndAwaitReply(text: String, source: String = "jarvis", timeoutMs: Long = 20_000L): String? {
        if (!isAgentActivelyListening()) return null
        val startSeq = synchronized(replyWaitLock) { lastReplySeq }
        enqueueUserMessage(text = text, source = source)
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1_000L, 45_000L)
        synchronized(replyWaitLock) {
            while (lastReplySeq == startSeq && _running.value && !ai.skydive.agent.core.JarvisPolicy.sleeping) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) return null
                try {
                    replyWaitLock.wait(remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
            return if (lastReplySeq != startSeq && !ai.skydive.agent.core.JarvisPolicy.sleeping) latestReplyText else null
        }
    }

    fun hasPendingMessage(messageId: String): Boolean =
        synchronized(lock) { _pendingUserMessages.value.any { it.id == messageId } }

    private fun invokeBestSpeakHook(text: String) {
        val primary = speakHook
        if (primary != null) {
            primary.invoke(text)
        } else {
            backgroundSpeakHook?.invoke(text)
        }
    }

    fun sendAgentReply(
        text: String,
        speak: Boolean = false,
        richCard: RichExplanationCard? = null
    ): AgentReplyMessage {
        val trimmed = text.trim()
        val reply = AgentReplyMessage(text = trimmed, spoken = speak)
        val timelineItem = ChatTimelineItem(
            sender = "agent",
            text = trimmed,
            source = if (speak) "voice" else "chat",
            richCard = richCard
        )
        synchronized(lock) {
            _agentReplies.value = (_agentReplies.value + reply).takeLast(MAX_MESSAGES)
            _chatTimeline.value = (_chatTimeline.value + timelineItem).takeLast(MAX_MESSAGES)
            remote.value?.takeIf { it.end == null }?.let { active ->
                remote.compareAndSet(active, active.copy(stage = "Done", percent = 100, end = System.currentTimeMillis()))
            }
        }
        synchronized(replyWaitLock) {
            latestReplyText = trimmed
            lastReplySeq++
            replyWaitLock.notifyAll()
        }
        _caption.value = trimmed
        if (!speak && _orbState.value == VoiceOrbState.THINKING) {
            _orbState.value = VoiceOrbState.IDLE
        }
        appendLog("Assistant: $trimmed")
        if (speak) {
            invokeBestSpeakHook(trimmed)
        }
        return reply
    }

    fun speakOnly(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        _caption.value = trimmed
        invokeBestSpeakHook(trimmed)
    }

    internal fun registerLiveFeedbackHook(hook: (String?) -> Unit) {
        liveFeedbackHook = hook
    }

    internal fun speakLiveFeedback(text: String) {
        val reply = text.trim()
        if (reply.isEmpty() || !isInLiveCall.value || callMuted.value ||
            ai.skydive.agent.core.JarvisPolicy.sleeping) return
        _caption.value = reply
        liveFeedbackHook?.invoke(reply)
    }

    internal fun stopLocalFeedback() {
        liveFeedbackHook?.invoke(null)
    }

    fun speakFastOnly(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        _caption.value = trimmed
        val fast = speakFastHook
        if (fast != null) fast(trimmed) else invokeBestSpeakHook(trimmed)
    }

    fun registerSpeakHook(hook: ((String) -> Unit)?, readyCheck: (() -> Boolean)? = null) {
        speakHook = hook
        ttsReadyHook = readyCheck
    }

    fun registerFastSpeakHook(hook: ((String) -> Unit)?) {
        speakFastHook = hook
    }

    fun registerStopSpeechHook(hook: (() -> Unit)?) {
        stopSpeechHook = hook
    }

    fun registerOverlayVoiceToggleHook(hook: (() -> Unit)?) {
        overlayVoiceToggleHook = hook
    }

    fun toggleVoiceFromOverlay(): Boolean {
        val h = overlayVoiceToggleHook ?: return false
        h.invoke()
        return true
    }

    fun stopAllSpeechAndHud() {
        _holoDossier.value = null
        ai.skydive.agent.education.VisualLessonState.dismiss()
        _highlight.value = null
        _taskProgress.value = null
        clearCursor()
        ai.skydive.agent.brain.HybridJarvisBrain.cancelActiveTurn()
        stopSpeechHook?.invoke()
        _orbState.value = VoiceOrbState.IDLE
        _caption.value = "Standing by"
    }

    fun unregisterSpeakHook(expectedHook: (String) -> Unit) {
        if (speakHook === expectedHook) {
            speakHook = null
            speakFastHook = null
            liveFeedbackHook = null
            stopSpeechHook = null
            overlayVoiceToggleHook = null
            ttsReadyHook = null
        }
    }

    fun registerBackgroundSpeakHook(hook: ((String) -> Unit)?, readyCheck: (() -> Boolean)? = null) {
        backgroundSpeakHook = hook
        backgroundTtsReadyHook = readyCheck
    }

    internal fun resetForTest() {
        synchronized(lock) {
            _running.value = false
            _activePort.value = AgentPrefs.DEFAULT_PORT
            _tokenRevision.value = 0
            _prefsRevision.value = 0
            _agentConnected.value = false
            _lastSeenMs.value = 0L
            _lastPolledAtMs.value = 0L
            activeWaiters.set(0)
            _activeListenerCount.value = 0
            _appInForeground.value = false
            _accessibilityConnected.value = false
            _lastServerError.value = null
            _lastRequestLatencyMs.value = 0L
            _adsSkippedCount.value = 0
            _brainLive.value = false
            _mode.value = AgentMode.ACT
            _orbState.value = VoiceOrbState.IDLE
            _micRmsDb.value = 0f
            _isInLiveCall.value = false
            _callStartedAtMs.value = 0L
            _callMuted.value = false
            _speakAmplitude.value = 0f
            _taskProgress.value = null
            _liveModeLabel.value = ""
            _voiceLanguage.value = VoiceLanguagePref.AUTO
            _pendingConfirmation.value = null
            _caption.value = "Ready whenever you are"
            _highlight.value = null
            _logs.value = emptyList()
            _pendingUserMessages.value = emptyList()
            _agentReplies.value = emptyList()
            _chatTimeline.value = emptyList()
            speakHook = null
            speakFastHook = null
            liveFeedbackHook = null
            stopSpeechHook = null
            overlayVoiceToggleHook = null
            ttsReadyHook = null
            backgroundSpeakHook = null
            backgroundTtsReadyHook = null
            lock.notifyAll()
        }
        synchronized(replyWaitLock) {
            lastReplySeq = 0L
            latestReplyText = ""
            replyWaitLock.notifyAll()
        }
        ai.skydive.agent.control.ExecutionControlGate.resetForTest()
        ai.skydive.agent.voice.JarvisSessionManager.resetForTest()
        ai.skydive.agent.brain.JarvisContextMemory.clear()
    }
}

/**
 * Foreground specialUse Service keeping the loopback MCP server and background TTS fallback
 * responsive while the user operates other apps (YouTube, Chrome, Settings, etc.).
 */
class McpService : Service() {

    companion object {
        // Brand-new channel ID ensures Android drops any old cached noisy notification channel
        private const val CHANNEL_ID = "jarvis_zero_sound_v4"
        private const val NOTIFICATION_ID = 4101
        private const val ACTION_START = "ai.skydive.agent.action.START_MCP"
        private const val ACTION_STOP = "ai.skydive.agent.action.STOP_MCP"
        private const val ACTION_RESTART = "ai.skydive.agent.action.RESTART_MCP"

        private const val ACTION_VOICE = "ai.skydive.agent.action.LIVE_VOICE"

        fun start(context: Context, voiceOnly: Boolean = false) {
            if (ai.skydive.agent.core.JarvisPolicy.asleep(context)) return
            val intent = Intent(context.applicationContext, McpService::class.java).apply {
                action = if (voiceOnly) ACTION_VOICE else ACTION_START
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }.onFailure { err ->
                val msg = err.message ?: err.javaClass.simpleName
                McpState.setLastServerError("Service start blocked: $msg")
                McpState.appendLog("Service start failed: $msg")
            }
        }

        fun restart(context: Context) {
            if (ai.skydive.agent.core.JarvisPolicy.asleep(context)) return
            val intent = Intent(context.applicationContext, McpService::class.java).apply {
                action = ACTION_RESTART
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }.onFailure { err ->
                val msg = err.message ?: err.javaClass.simpleName
                McpState.setLastServerError("Service restart blocked: $msg")
                McpState.appendLog("Service restart failed: $msg")
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, McpService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.applicationContext.startService(intent)
            }
        }
    }

    @Volatile private var bridgeRequested = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var voiceMonitor: Job? = null
    private var linkMonitor: Job? = null
    @Volatile private var server: McpServer? = null
    @Volatile private var closing = false
    private fun stopped() = closing || ai.skydive.agent.core.JarvisPolicy.sleeping
    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "SkydiveMcpLifecycle").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        if (stopped()) return
        ensureNotificationChannel()
        McpState.setMode(AgentPrefs.getMode(applicationContext))
        McpState.setActivePort(AgentPrefs.getPort(applicationContext))
        // Delegate background TTS to the shared VoiceAssistantEngine (avoids duplicate AndroidTtsProvider/AudioTrack)
        val (_, sharedEngine) = ai.skydive.agent.voice.VoiceAssistantEngine.getShared(applicationContext)
        McpState.registerBackgroundSpeakHook(
            hook = { text -> sharedEngine.speak(text) },
            readyCheck = { true }
        )
    }

    @Volatile private var latestStartId = -1

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (ai.skydive.agent.core.JarvisPolicy.asleep(this)) {
            promoteToForegroundSafe()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            bridgeRequested = false
            serviceExecutor.execute { stopServerAndService(startId) }
            return START_NOT_STICKY
        }
        // Re-bind background TTS hook if VoiceAssistantEngine was recreated after Quit -> Reopen
        val (_, sharedEngine) = ai.skydive.agent.voice.VoiceAssistantEngine.getShared(applicationContext)
        McpState.registerBackgroundSpeakHook(
            hook = { text -> sharedEngine.speak(text) },
            readyCheck = { true }
        )

        // Starting a call alone must not open a network listener or leave an idle service.
        val voiceStart = intent?.action == ACTION_VOICE
        if (!voiceStart) {
            bridgeRequested = true
            if (linkMonitor == null) linkMonitor = serviceScope.launch {
                while (!stopped()) {
                    kotlinx.coroutines.delay(2000)
                    if (McpState.brainLive.value) McpState.isAgentActivelyListening()
                }
            }
        }
        if (!promoteToForeground()) {
            promoteToForegroundSafe()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL && McpState.isInLiveCall.value) {
            acquireWakeLock()
        }
        if (voiceStart) {
            voiceMonitor?.cancel()
            voiceMonitor = serviceScope.launch {
                // Renew the bounded 5-min PARTIAL_WAKE_LOCK every 4 min strictly during an active live call
                // so 24h calls never stall silently in Doze, while releasing immediately when the call ends.
                while (!stopped() && McpState.isInLiveCall.value) {
                    if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) renewWakeLock()
                    kotlinx.coroutines.delay(4L * 60L * 1000L)
                }
                releaseWakeLock()
                if (bridgeRequested) promoteToForeground() else stopSelf()
            }
            return START_NOT_STICKY
        }
        val shouldRestart = intent?.action == ACTION_RESTART
        serviceExecutor.execute {
            if (shouldRestart) {
                runCatching { server?.stop() }
                server = null
                McpState.setRunning(false)
                McpState.appendLog("Restarting local connection…")
            }
            startServerIfNeeded()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        closing = true
        serviceScope.cancel()
        McpState.registerBackgroundSpeakHook(null, null)
        runCatching { server?.stop() }
        server = null
        releaseWakeLock()
        McpState.setRunning(false)
        serviceExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun startServerIfNeeded() {
        if (stopped()) return
        if (server?.isRunning() == true) {
            McpState.setRunning(true)
            return
        }
        val preferredPort = AgentPrefs.getPort(applicationContext)
        val token = AgentPrefs.getOrCreateToken(applicationContext)
        val (backend, _) = ai.skydive.agent.voice.VoiceAssistantEngine.getShared(applicationContext)
        val candidatePorts = buildList {
            add(preferredPort)
            for (p in AgentPrefs.FALLBACK_PORTS) {
                if (p != preferredPort) add(p)
            }
        }

        var boundPort: Int? = null
        var lastError: Throwable? = null

        for (candidate in candidatePorts) {
            if (stopped()) return
            val instance = McpServer(
                port = candidate,
                expectedToken = token,
                backend = backend,
                onAgentConnected = { trigger -> McpState.markAgentConnected(trigger) },
                onAgentDisconnected = { reason -> McpState.disconnectAgent(reason) },
                onRequestLatency = { ms -> McpState.recordRequestLatency(ms) },
                onLog = { msg -> McpState.appendLog(msg) }
            )
            val result = runCatching {
                instance.start()
                server = instance
                boundPort = candidate
            }
            if (result.isSuccess) {
                lastError = null
                break
            }
            val err = result.exceptionOrNull()
            lastError = err
            if (err !is java.net.BindException) {
                val retry = runCatching {
                    Thread.sleep(150L)
                    instance.start()
                    server = instance
                    boundPort = candidate
                }
                if (retry.isSuccess) {
                    lastError = null
                    break
                }
                lastError = retry.exceptionOrNull()
                break
            }
        }

        if (stopped()) { server?.stop(); server = null; return }
        val active = boundPort
        if (active != null) {
            if (active != preferredPort) {
                AgentPrefs.setPort(applicationContext, active)
                McpState.appendLog("Port $preferredPort was busy — auto-switched to 127.0.0.1:$active")
            }
            McpState.setActivePort(active)
            McpState.setRunning(true)
            updateForegroundNotification(active)
        } else {
            val msg = lastError?.message ?: "all candidate ports busy"
            McpState.setLastServerError(msg)
            McpState.setRunning(false)
            McpState.appendLog("Couldn't start local connection: $msg")
        }
    }

    private fun updateForegroundNotification(port: Int) {
        runCatching {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.notify(NOTIFICATION_ID, buildNotification(port))
        }
    }

    private fun promoteToForegroundSafe() {
        runCatching {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            androidx.core.app.ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(McpState.activePort.value), type)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        }
    }

    private fun stopServerAndService(stopId: Int = -1) {
        bridgeRequested = false
        McpState.setRunning(false)
        runCatching { server?.stop() }
        server = null
        releaseWakeLock()
        McpState.setHighlight(null)
        McpState.setRunning(false)
        if (ai.skydive.agent.BuildConfig.ENABLE_SCREEN_CONTROL) {
            runCatching { ai.skydive.agent.overlay.OverlayService.stop(applicationContext) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        if (stopId >= 0) {
            if (latestStartId == stopId) stopSelf(stopId)
        } else {
            stopSelf()
        }
    }

    private fun promoteToForeground(): Boolean {
        val notification = buildNotification(McpState.activePort.value)
        val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val usingMic = hasMic && ai.skydive.agent.voice.JarvisSessionManager.isSessionActive()
        var type = 0
        if (Build.VERSION.SDK_INT >= 30 && usingMic) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (Build.VERSION.SDK_INT >= 34 && bridgeRequested) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        }
        if (Build.VERSION.SDK_INT >= 34 && type == 0) return false
        return runCatching {
            androidx.core.app.ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            true
        }.onFailure { err ->
            McpState.appendLog("Foreground start deferred: ${err.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    private fun buildNotification(port: Int = AgentPrefs.getPort(applicationContext)): Notification {
        val openPending = packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            launch.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            PendingIntent.getActivity(
                this,
                0,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val stopIntent = Intent(this, McpService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val live = McpState.isInLiveCall.value
        val endCall = PendingIntent.getBroadcast(
            this, 2, Intent(this, CallActionReceiver::class.java).setAction("ai.skydive.agent.END"),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_notif)
            .setContentTitle("JARVIS AI is ready")
            .setContentText(if (live) "Live call in progress" else "Private MCP on 127.0.0.1:$port")
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .apply { if (openPending != null) setContentIntent(openPending) }
            .addAction(0, if (live) "End call" else "Disconnect", if (live) endCall else stopPending)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS AI calls and connections",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps your private JARVIS AI connection ready silently."
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Skydive::McpBridgeWakeLock").apply {
                setReferenceCounted(false)
                acquire(5L * 60L * 1000L) // Short 5-min timeout avoids Play Vitals Excessive WakeLock penalty
            }
        }
    }

    private fun renewWakeLock() {
        runCatching {
            val wl = wakeLock
            if (wl != null) {
                wl.acquire(5L * 60L * 1000L)
            } else {
                acquireWakeLock()
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            wakeLock = null
        }
    }
}
