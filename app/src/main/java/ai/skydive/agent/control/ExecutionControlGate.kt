package ai.skydive.agent.control

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Clean-room Android Kotlin port of SoloDive's MIT-licensed control architecture:
 * - `SharedExecutionGate.swift`: one atomic process-local lease across Voice, Chat, Overlay & MCP
 * - `RunGate.swift` + `RunReceiptTimeline.swift`: truthful bounded lifecycle receipts (zero prompts/secrets)
 * - `TaskInteraction.swift`: `ExplicitTakeoverInterlock` (user pause wins; explicit resume required)
 * - `OneTaskModelPicker.swift`: transient one-turn model override slot (auto-reverts to AUTO after send)
 * - `ProviderReadiness.swift`: pure computed readiness state (never fakes a green "Connected" badge)
 *
 * Designed for Android phone speed: user-initiated voice/chat barge-in preempts prior turns in <1 ms
 * so fast reflexes stay instant, while stale/duplicate/background MCP actions never collide or override
 * a user pause!
 */
enum class ExecutionOwner(val displayName: String) {
    VOICE_TASK("Voice task"),
    CHAT_TASK("Chat task"),
    LOCAL_REFLEX("Local reflex"),
    MCP_TOOL("MCP tool"),
    OVERLAY_ACTION("Overlay action")
}

enum class ExecutionRoute(val label: String) {
    PENDING("Preparing"),
    STOP("Stop"),
    SMALL_TALK("Instant talk"),
    LOCAL_REFLEX("Local action"),
    MULTI_REFLEX("Multi-step action"),
    SCREEN_VISUAL("Screen vision"),
    BRIEFING("Verified briefing"),
    ON_DEVICE_QWEN("On-device Qwen"),
    EXTERNAL_QWEN("Local server"),
    CLOUD_AI("Cloud AI"),
    ANTIGEM_MCP("AntiGem MCP"),
    MCP_DIRECT("MCP phone tool")
}

enum class RunReceiptKind(val title: String) {
    ADMITTED("Admitted"),
    ROUTE_SELECTED("Route selected"),
    DISPATCH_ATTEMPTED("Dispatch attempted"),
    COMPLETED("Completed"),
    BLOCKED_BEFORE_DISPATCH("Blocked before dispatch"),
    BLOCKED_AFTER_ATTEMPT("Blocked after attempt"),
    STOP_REQUESTED("Stop requested"),
    USER_TAKEOVER("User takeover"),
    CANCELLED_PREEMPTED("Replaced by newer request"),
    OUTCOME_UNCONFIRMED("Outcome unconfirmed"),
    INTERLOCK_RELEASED("Interlock released")
}

enum class OneTaskModelOverride(val id: String, val label: String) {
    AUTO("auto", "Auto"),
    QWEN_LOCAL("qwen", "Qwen"),
    CLOUD("cloud", "Cloud"),
    ANTIGEM("antigem", "AntiGem");

    companion object {
        fun fromId(raw: String?): OneTaskModelOverride =
            entries.firstOrNull { it.id == raw?.trim()?.lowercase() } ?: AUTO
    }
}

enum class ControlReadiness(val badgeText: String) {
    READY("Ready"),
    PAUSED_BY_USER("Paused by you"),
    UNRESOLVED("Review needed"),
    NEEDS_SCREEN_CONTROL("Enable Screen Control"),
    KEY_OR_MODEL_MISSING("Add model or key"),
    OFFLINE("Offline");

    companion object {
        fun evaluate(
            userPaused: Boolean,
            unresolvedCount: Int,
            accessibilityConnected: Boolean,
            hasOnDeviceModel: Boolean,
            hasCloudKey: Boolean,
            antiGemLive: Boolean
        ): ControlReadiness = when {
            unresolvedCount > 0 -> UNRESOLVED
            userPaused -> PAUSED_BY_USER
            !accessibilityConnected -> NEEDS_SCREEN_CONTROL
            hasOnDeviceModel || hasCloudKey || antiGemLive -> READY
            else -> KEY_OR_MODEL_MISSING
        }
    }
}

@ConsistentCopyVisibility
data class ExecutionLease internal constructor(
    internal val nonce: UUID,
    val runId: UUID,
    val runNumber: Long,
    val owner: ExecutionOwner,
    internal val ignoreUserPause: Boolean = false
)

data class RunReceipt(
    val id: UUID = UUID.randomUUID(),
    val timestampMs: Long,
    val kind: RunReceiptKind,
    val route: ExecutionRoute,
    val note: String = ""
)

data class ExecutionRunRecord(
    val id: UUID,
    val number: Long,
    val owner: ExecutionOwner,
    val route: ExecutionRoute,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val receipts: List<RunReceipt> = emptyList(),
    val omittedReceipts: Int = 0
) {
    val latestKind: RunReceiptKind? get() = receipts.lastOrNull()?.kind
    val isFinished: Boolean get() = finishedAtMs != null
}

data class ExecutionTimelineSnapshot(
    val activeOwner: ExecutionOwner? = null,
    val activeRunId: UUID? = null,
    val unresolvedCount: Int = 0,
    val userPaused: Boolean = false,
    val omittedRuns: Int = 0,
    val records: List<ExecutionRunRecord> = emptyList()
) {
    val drained: Boolean get() = activeOwner == null && unresolvedCount == 0
    val available: Boolean get() = drained && !userPaused

    fun blockMessage(): String? = when {
        unresolvedCount > 0 -> "Previous action outcome is unconfirmed — review before running a new background action."
        userPaused -> "Paused by you — tap Resume before background control runs again."
        activeOwner != null -> "${activeOwner.displayName} is currently running."
        else -> null
    }
}

object ExecutionControlGate {

    private const val MAX_RUNS = 24
    private const val MAX_RECEIPTS_PER_RUN = 48
    private const val MAX_NOTE_LEN = 48

    private val lock = ReentrantLock()
    private var activeLease: ExecutionLease? = null
    private var activeAttempted: Boolean = false
    private val unresolvedLeases = LinkedHashMap<UUID, ExecutionLease>()
    private var userPaused: Boolean = false
    private var sequence: Long = 0L
    private var omittedRuns: Int = 0
    private val records = ArrayList<ExecutionRunRecord>(MAX_RUNS)

    private val _timeline = MutableStateFlow(ExecutionTimelineSnapshot())
    val timeline: StateFlow<ExecutionTimelineSnapshot> = _timeline.asStateFlow()

    private val _oneTaskModel = MutableStateFlow(OneTaskModelOverride.AUTO)
    val oneTaskModel: StateFlow<OneTaskModelOverride> = _oneTaskModel.asStateFlow()

    // --- One-Task Model Override Slot (SoloDive OneTaskModelSlot) ---

    fun selectOneTaskModel(choice: OneTaskModelOverride) {
        lock.withLock {
            _oneTaskModel.value = choice
        }
    }

    /** Consumes the pending one-turn model pin and immediately snaps back to AUTO. */
    fun takeOneTaskModel(): OneTaskModelOverride = lock.withLock {
        val current = _oneTaskModel.value
        _oneTaskModel.value = OneTaskModelOverride.AUTO
        current
    }

    fun peekOneTaskModel(): OneTaskModelOverride = _oneTaskModel.value

    // --- Single-Flight Execution Lease & Bounded Receipt Timeline ---

    fun beginRun(
        owner: ExecutionOwner,
        route: ExecutionRoute = ExecutionRoute.PENDING,
        preemptPrevious: Boolean = false,
        ignoreUserPause: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): ExecutionLease? = lock.withLock {
        if (userPaused && !ignoreUserPause) return null
        if (unresolvedLeases.isNotEmpty() && !preemptPrevious) return null

        val existing = activeLease
        if (existing != null) {
            if (!preemptPrevious) return null
            // User-initiated barge-in cleanly supersedes the prior in-flight user turn
            appendReceiptLocked(existing.runId, RunReceiptKind.CANCELLED_PREEMPTED, route = null, note = "superseded", nowMs = nowMs, finish = true)
            activeLease = null
            activeAttempted = false
        }

        val runNum = ++sequence
        val runId = UUID.randomUUID()
        val lease = ExecutionLease(
            nonce = UUID.randomUUID(),
            runId = runId,
            runNumber = runNum,
            owner = owner,
            ignoreUserPause = ignoreUserPause
        )
        activeLease = lease
        activeAttempted = false

        val initial = ArrayList<RunReceipt>(4)
        initial.add(RunReceipt(timestampMs = nowMs, kind = RunReceiptKind.ADMITTED, route = route))
        if (route != ExecutionRoute.PENDING) {
            initial.add(RunReceipt(timestampMs = nowMs, kind = RunReceiptKind.ROUTE_SELECTED, route = route))
        }
        records.add(
            ExecutionRunRecord(
                id = runId,
                number = runNum,
                owner = owner,
                route = route,
                startedAtMs = nowMs,
                receipts = initial
            )
        )
        if (records.size > MAX_RUNS) {
            records.removeAt(0)
            omittedRuns++
        }
        publishLocked()
        lease
    }

    fun selectRoute(lease: ExecutionLease, route: ExecutionRoute, nowMs: Long = System.currentTimeMillis()): Unit = lock.withLock {
        if (activeLease != lease) return@withLock
        val idx = records.indexOfLast { it.id == lease.runId }
        if (idx >= 0 && records[idx].route != route) {
            val rec = records[idx]
            records[idx] = rec.copy(route = route)
            appendReceiptLocked(lease.runId, RunReceiptKind.ROUTE_SELECTED, route = route, note = "", nowMs = nowMs, finish = false)
            publishLocked()
        }
    }

    fun markAttempt(lease: ExecutionLease, note: String = "", nowMs: Long = System.currentTimeMillis()): Boolean = lock.withLock {
        if (activeLease != lease) return false
        if (!activeAttempted) {
            activeAttempted = true
            appendReceiptLocked(lease.runId, RunReceiptKind.DISPATCH_ATTEMPTED, route = null, note = sanitizeNote(note), nowMs = nowMs, finish = false)
            publishLocked()
        }
        true
    }

    fun finishCompleted(lease: ExecutionLease, note: String = "", nowMs: Long = System.currentTimeMillis()): Boolean = lock.withLock {
        if (activeLease != lease) return false
        activeLease = null
        activeAttempted = false
        appendReceiptLocked(lease.runId, RunReceiptKind.COMPLETED, route = null, note = sanitizeNote(note), nowMs = nowMs, finish = true)
        publishLocked()
        true
    }

    fun finishBlocked(lease: ExecutionLease, note: String = "", nowMs: Long = System.currentTimeMillis()): Boolean = lock.withLock {
        if (activeLease != lease) return false
        val kind = if (activeAttempted) RunReceiptKind.BLOCKED_AFTER_ATTEMPT else RunReceiptKind.BLOCKED_BEFORE_DISPATCH
        activeLease = null
        activeAttempted = false
        appendReceiptLocked(lease.runId, kind, route = null, note = sanitizeNote(note), nowMs = nowMs, finish = true)
        publishLocked()
        true
    }

    fun markUnresolved(lease: ExecutionLease, note: String = "", nowMs: Long = System.currentTimeMillis()): Boolean = lock.withLock {
        if (activeLease != lease) return false
        activeLease = null
        activeAttempted = false
        unresolvedLeases[lease.nonce] = lease
        appendReceiptLocked(lease.runId, RunReceiptKind.OUTCOME_UNCONFIRMED, route = null, note = sanitizeNote(note), nowMs = nowMs, finish = true)
        publishLocked()
        true
    }

    // --- Explicit User Takeover Interlock (SoloDive ExplicitTakeoverInterlock) ---

    fun pauseByUserTakeover(
        reason: String = "manual",
        markActiveUnresolved: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) = lock.withLock {
        userPaused = true
        val existing = activeLease
        if (existing != null) {
            appendReceiptLocked(existing.runId, RunReceiptKind.USER_TAKEOVER, route = null, note = sanitizeNote(reason), nowMs = nowMs, finish = true)
            activeLease = null
            activeAttempted = false
            if (markActiveUnresolved) {
                unresolvedLeases[existing.nonce] = existing
                appendReceiptLocked(existing.runId, RunReceiptKind.OUTCOME_UNCONFIRMED, route = null, note = sanitizeNote(reason), nowMs = nowMs, finish = true)
            }
        }
        publishLocked()
    }

    /** Invalidate only the old MCP lease. A window switch is not an explicit user Pause. */
    fun noteHumanWindowSwitch(nowMs: Long = System.currentTimeMillis()): Boolean = lock.withLock {
        val existing = activeLease ?: return false
        if (existing.owner != ExecutionOwner.MCP_TOOL) return false
        appendReceiptLocked(existing.runId, RunReceiptKind.USER_TAKEOVER, route = null, note = "window_switch", nowMs = nowMs, finish = true)
        activeLease = null
        activeAttempted = false
        publishLocked()
        true
    }

    /** Requires explicit user confirmation; optionally clears unresolved latch after user review. */
    fun resumeAfterUserConfirmation(
        userConfirmed: Boolean,
        acknowledgeUnresolved: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = lock.withLock {
        if (!userConfirmed) return false
        if (unresolvedLeases.isNotEmpty() && !acknowledgeUnresolved) return false
        if (acknowledgeUnresolved && unresolvedLeases.isNotEmpty()) {
            val cleared = unresolvedLeases.values.toList()
            unresolvedLeases.clear()
            for (u in cleared) {
                appendReceiptLocked(u.runId, RunReceiptKind.INTERLOCK_RELEASED, route = null, note = "reviewed", nowMs = nowMs, finish = true)
            }
        }
        userPaused = false
        publishLocked()
        true
    }

    fun isUserPaused(): Boolean = lock.withLock { userPaused }

    fun unresolvedCount(): Int = lock.withLock { unresolvedLeases.size }

    fun resetForSession() = lock.withLock {
        activeLease = null
        activeAttempted = false
        unresolvedLeases.clear()
        userPaused = false
        publishLocked()
    }

    internal fun ownsTurn(lease: ExecutionLease): Boolean = lock.withLock {
        activeLease == lease &&
            lease.owner in setOf(ExecutionOwner.CHAT_TASK, ExecutionOwner.VOICE_TASK) &&
            (lease.ignoreUserPause || (!userPaused && unresolvedLeases.isEmpty()))
    }

    fun activeOwner(): ExecutionOwner? = lock.withLock { activeLease?.owner }

    fun clearTimeline() = lock.withLock {
        records.clear()
        omittedRuns = 0
        publishLocked()
    }

    internal fun resetForTest() = lock.withLock {
        activeLease = null
        activeAttempted = false
        unresolvedLeases.clear()
        userPaused = false
        sequence = 0L
        omittedRuns = 0
        records.clear()
        _oneTaskModel.value = OneTaskModelOverride.AUTO
        publishLocked()
    }

    private fun appendReceiptLocked(
        runId: UUID,
        kind: RunReceiptKind,
        route: ExecutionRoute?,
        note: String,
        nowMs: Long,
        finish: Boolean
    ) {
        val idx = records.indexOfLast { it.id == runId }
        if (idx < 0) return
        val rec = records[idx]
        val finalRoute = route ?: rec.route
        val nextReceipts = ArrayList(rec.receipts)
        nextReceipts.add(RunReceipt(timestampMs = nowMs, kind = kind, route = finalRoute, note = note))
        var omitted = rec.omittedReceipts
        if (nextReceipts.size > MAX_RECEIPTS_PER_RUN) {
            nextReceipts.removeAt(0)
            omitted++
        }
        records[idx] = rec.copy(
            route = finalRoute,
            finishedAtMs = if (finish) nowMs else rec.finishedAtMs,
            receipts = nextReceipts,
            omittedReceipts = omitted
        )
    }

    private fun sanitizeNote(raw: String): String =
        raw.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_NOTE_LEN)

    private fun publishLocked() {
        _timeline.value = ExecutionTimelineSnapshot(
            activeOwner = activeLease?.owner,
            activeRunId = activeLease?.runId,
            unresolvedCount = unresolvedLeases.size,
            userPaused = userPaused,
            omittedRuns = omittedRuns,
            records = records.toList()
        )
    }
}
